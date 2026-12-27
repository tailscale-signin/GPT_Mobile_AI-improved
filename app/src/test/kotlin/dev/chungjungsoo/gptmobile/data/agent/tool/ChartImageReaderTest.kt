package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartImageReaderTest {
    private val page = "https://reports.example.com/article/"
    private val chart = "https://static.example.com/chart.webp"

    @Test fun extractsOnlyCandidateImagesWithoutFollowingMarkupOrCrossingScope() {
        val html = """
            <base href="https://outside.test/"><article>Benchmark rankings
            <img data-src="$chart"><img src="$chart">
            <img src="data:image/png;base64,junk"><img src="//outside.test/scores.png">
            <img src="/logo.png"><img src="/tracker.png" width="1">
            <img src="cookies.jpg" hidden><script><img src="scripted.jpg"></script>
            <img src="scores.jpg?token=secret"><img src="local.png">
            </article><footer><img src="more.jpg"></footer>
        """.trimIndent()
        val local = page + "local.png"
        assertEquals(mapOf("chartImage1" to chart, "chartImage2" to local), ChartImageReader.candidates(html, page, emptyList(), emptyList(), null))
        assertEquals(mapOf("chartImage1" to local), ChartImageReader.candidates(html, page, listOf("example.com"), listOf("static.example.com"), null))
        assertTrue(ChartImageReader.candidates(html, page, listOf("other.test"), emptyList(), null).isEmpty())
    }

    @Test fun recognizesLinkedAndLazyLoadedFiguresBeforeDecoding() {
        val html = """<article>Rankings <a href="$chart">Chart</a><img data-original="scores.png"></article>"""
        assertEquals(listOf(chart, page + "scores.png"), ChartImageReader.candidates(html, page, emptyList(), emptyList(), null).values.toList())
    }

    @Test fun aPartialScoreCannotBecomeASmallerValueWhenTheToolBudgetIsTight() {
        val top = "A | 230"
        val full = "$top\nB | 195"
        assertEquals("", ChartImageReader.completeRows(full, "A | 23"))
        assertEquals(top, ChartImageReader.completeRows(full, top))
        assertEquals(top, ChartImageReader.completeRows(full, "$top\nB | 19"))
        assertEquals(full, ChartImageReader.completeRows(full, full))
    }

    @Test fun limitsCandidatesAndIgnoresUnrelatedImages() {
        val html = (1..9).joinToString("") { """<img src="$it.jpg">""" }
        assertTrue(ChartImageReader.candidates(html, page, emptyList(), emptyList(), null).isEmpty())
        val candidates = ChartImageReader.candidates(html, page, emptyList(), emptyList(), "Show the benchmark rankings")
        assertEquals((1..4).map { page + "$it.jpg" }, candidates.values.toList())
    }

    @Test fun directFigureRequiresHttpsAndAPlainStillImageUrl() {
        assertTrue(ChartImageReader.isFigureUrl(chart))
        for (url in listOf("http://example.com/rank.png", "https://a:b@example.com/rank.png", "https://example.com:80/rank.png", "$chart?q", "$chart#extra", "$chart.svg", "file:///local.png")) {
            assertFalse(url, ChartImageReader.isFigureUrl(url))
        }
    }

    @Test fun ordersColumnsByGeometryWithoutInventingAMissingCell() {
        val spans = listOf(
            ChartImageReader.Span(220, 12, 12, "1,234"),
            ChartImageReader.Span(80, 34, 12, "B"),
            ChartImageReader.Span(0, 10, 12, "1"),
            ChartImageReader.Span(80, 11, 12, "A\u202E\n"),
            ChartImageReader.Span(0, 34, 12, "2")
        )
        assertEquals("1 | A | 1,234\n2 | B", ChartImageReader.transcript(spans))
        assertNull(ChartImageReader.transcript(emptyList()))
        assertNull(ChartImageReader.transcript(List(513) { spans.first() }))
    }
}
