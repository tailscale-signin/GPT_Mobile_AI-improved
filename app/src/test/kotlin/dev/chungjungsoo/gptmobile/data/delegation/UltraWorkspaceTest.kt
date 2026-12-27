package dev.chungjungsoo.gptmobile.data.delegation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraWorkspaceTest {
    @Test fun unfinishedReadCannotBeReplayedAsEvidence() {
        val read = UltraReadProgress()
        read.markStarted()
        assertTrue(read.started)
        assertNull(read.continuation("task"))
        read.capture("Observed 41 participants.")
        read.capture("Unrelated second result.")
        val resumed = requireNotNull(read.continuation("original task"))
        assertTrue(resumed.contains("original task"))
        assertTrue(resumed.contains("Observed 41 participants."))
        assertFalse(resumed.contains("Unrelated"))
        assertNull(read.continuation("third attempt"))
        assertFalse(read.claimAnswer())
    }

    @Test fun aReservedAnswerCannotBeChargedTwice() {
        val read = UltraReadProgress()
        read.capture("a".repeat(1199) + "🌍")
        assertEquals(1199, read.excerpt.length)
        assertTrue(read.claimAnswer())
        assertNull(read.continuation("task"))
    }

    @Test fun aSearchSharesDiverseWholeLinksInsteadOfEngineDiagnostics() {
        val search = UltraAgentDispatch("researcher", true)
        val longLink = "https://long.test/" + "a".repeat(1000)
        val report = "The observed sample included 41 participants."
        search.retain(
            "web_search",
            """
            {"engines":[{"message":"${"diagnostic".repeat(200)}"}],"results":[
                {"url":"$longLink","snippet":"will not fit alongside the other sources"},
                {"url":"https://one.test/A?utm_medium=app","snippet":"${"large ".repeat(300)}"},
                {"url":"https://one.test/A","snippet":"duplicate"},
                {"url":"https://one.test/B","snippet":"another page"},
                {"url":"https://two.test/report","publishedDate":"2026-01-03","snippet":"$report"},
                {"url":"https://secret@bad.test/hide","snippet":"inadmissible"},
                {"url":"https://three.test/results","snippet":"third publisher"}
            ]}
            """.trimIndent()
        )
        search.retain("web_search", "Do not replace the original result.")
        val leads = search.observedExcerpt
        assertTrue(leads.length in 1199..1200)
        assertTrue(leads.contains("https://one.test/A?utm_medium=app"))
        assertTrue(leads.contains("https://two.test/report"))
        assertTrue(leads.contains("2026-01-03"))
        assertTrue(leads.indexOf("https://three.test/results") in 0 until leads.indexOf("https://one.test/B"))
        assertTrue(leads.contains(report))
        assertFalse(listOf("diagnostic", "duplicate", "long.test", "secret", "inadmissible", "replace").any { it in leads })
        val workspace = UltraWorkspace()
        val claim = "Finding: sample | 41 | $report"
        assertEquals(0, workspace.record("researcher", leads, claim, 10, 100).matched)
        assertTrue(workspace.instruction("crawler").contains("https://two.test/report"))
        assertTrue(workspace.brief(false).contains("verify sample"))
        assertEquals(1, workspace.record("crawler", report, claim, 10, 100).matched)
        assertFalse(workspace.brief(false).contains("verify sample"))
    }

    @Test fun identicalPageTextCanSubstantiateAnEarlierLead() {
        val workspace = UltraWorkspace()
        val text = "The report records 314 observations."
        val claim = "Finding: size | 314 | $text"
        assertEquals(0, workspace.record("researcher", text, claim, 10, 100).matched)
        assertEquals(1, workspace.record("crawler", text, claim, 10, 100).matched)
        assertTrue(workspace.brief().contains("Observed crawler"))
        assertFalse(workspace.brief().contains("Observed researcher"))
    }

    @Test fun internationalHostsShareAKeyAndKeepTheirOriginalNavigationUrl() {
        val read = UltraAgentDispatch("researcher", true)
        read.retain(
            "web_search",
            """{"results":[{"url":"https://bücher.example/Über","snippet":"First"},{"url":"https://xn--bcher-kva.example/Über","snippet":"Mirror"}]}"""
        )
        assertTrue(read.observedExcerpt.contains("https://bücher.example/Über"))
        assertFalse(read.observedExcerpt.contains("Mirror"))
        val links = UltraAgentDispatch("researcher", true)
        links.retain("news", "Story · https://one.test/details\nhttps://two.test/story")
        assertTrue(links.observedExcerpt.contains("https://one.test/details"))
        assertTrue(links.observedExcerpt.contains("https://two.test/story"))
    }

    @Test fun textIsBoundedAndMalformedJsonCannotCreateAnIncompleteLink() {
        val read = UltraAgentDispatch("researcher", true)
        read.retain("web_search", "Unstructured summary " + "🌍".repeat(1000))
        assertTrue(read.observedExcerpt.contains("Unstructured summary"))
        assertTrue(read.observedExcerpt.length <= 1200)
        assertFalse(read.observedExcerpt.last().isHighSurrogate())
        val malformed = UltraAgentDispatch("researcher", true)
        malformed.retain("web_search", """{"results":[{"url":"https://broken.test/path""")
        assertFalse(malformed.observedExcerpt.contains("https:"))
    }

    @Test fun deniedAndUnusableSearchResultsCannotIntroduceLinksOrQuotes() {
        val denied = UltraAgentDispatch("researcher", false)
        denied.retain("web_search", """{"results":[{"url":"https://denied.test/"}]}""")
        assertFalse(denied.progress.started)
        val news = UltraAgentDispatch("researcher", true)
        news.retain("news", """{"results":[{"url":"https://secret@bad.test/"},{"status":"failed","url":"https://failed.test/"}]}""")
        assertFalse(news.observedExcerpt.contains("https:"))
        assertFalse(news.observedExcerpt.contains("secret"))
        assertTrue(news.observedExcerpt.contains("No usable"))
    }

    @Test fun unsupportedConsensusRoutesToVerificationUntilAQuoteIsObserved() {
        val workspace = UltraWorkspace()
        repeat(2) { workspace.record("writer", "", "Finding: size | 41 | unknown", 10, 100) }
        assertTrue(workspace.brief(false).contains("verify size"))
        val passage = "A total of 41 participants responded."
        workspace.record("reader", passage, "Finding: size | 41 | $passage", 10, 100)
        assertFalse(workspace.brief(false).contains("verify size"))
        assertFalse(workspace.brief(false).contains(passage))
        assertTrue(workspace.instruction("critic").contains(passage))
    }
}
