package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CitationLinksTest {
    private val report = "https://apnews.com/article/orion-example-dead-3f1c0a97be5d42d8a6e0"
    private val library = "https://en.wikipedia.org/wiki/Orion_(Example)"
    private val observed = listOf(report, library, "https://www.reuters.com/world/orion-example-2025-07-24/")

    @Test fun aMiscopiedAddressIsRestoredAndAnInventedOneIsRemoved() {
        val garbled = "https://apnews.com/article/orion-example-dead-3f1c0a97be5d4d8a6e00"
        assertEquals("Reported by [AP]($report).", CitationLinks.check("Reported by [AP]($garbled).", observed))
        assertEquals("Reported by AP.", CitationLinks.check("Reported by [AP](https://apnews.com/article/something-else-entirely-0000).", observed))
        assertEquals("Reported by a blog.", CitationLinks.check("Reported by [a blog](https://unseen.example/post).", observed))
    }

    @Test fun observedLinksAndOrdinaryTextStayExactlyAsWritten() {
        val answer = "Yes [AP]($report), [Orion]($library) and [Reuters](https://www.reuters.com/world/orion-example-2025-07-24/).\n" +
            "A list [1] and [note] stay, as does [mail](mailto:desk@example.org) and an array[0](x).\n" +
            "![photo](https://images.example/one.png)\n```\n[code](https://unseen.example/in-code)\n```\nDone [open"
        assertEquals(answer, CitationLinks.check(answer, observed))
    }

    @Test fun compactLinksKeepAttributionAcrossEverySplitWithoutDroppingDistinctSections() {
        val garbled = "https://apnews.com/article/orion-example-dead-3f1c0a97be5d4d8a6e00"
        val answer = "Reported by [AP]($garbled). [The wire]($report) also reported this. See [section]($report#timeline)."
        val sources = observed + "$report#timeline"
        assertEquals(answer.replace(garbled, report), CitationLinks.check(answer, sources))
        for (size in 1..answer.length) {
            val links = CitationLinks(sources, compact = true)
            val streamed = answer.chunked(size).joinToString("") { links.accept(it) } + links.finish()
            assertEquals("Reported by [AP]($report). The wire also reported this. See [section]($report#timeline).", streamed)
        }
    }

    @Test fun anAddressBetweenTwoEquallyCloseSourcesIsNotGuessed() {
        val sources = listOf("https://news.example.org/story-1a", "https://news.example.org/story-1b")
        assertEquals("See this.", CitationLinks.check("See [this](https://news.example.org/story-1c).", sources))
    }

    @Test fun everyWayOfSplittingTheStreamGivesTheSameText() {
        val answer = "Yes [AP](https://apnews.com/article/orion-example-dead-3f1c0a97be5d4d8a6e00), [Orion]($library), [gone](https://unseen.example/a) [1] end."
        val whole = CitationLinks.check(answer, observed)
        for (size in 1..answer.length) {
            val links = CitationLinks(observed)
            val streamed = answer.chunked(size).joinToString("") { links.accept(it) } + links.finish()
            assertEquals("chunk size $size", whole, streamed)
        }
    }

    @Test fun surroundingPunctuationIsNotPartOfAnObservedAddress() {
        assertEquals(
            setOf("https://example.org/a", library, "https://example.org/b"),
            CitationLinks.observedIn("(see https://example.org/a), [x]($library). {\"url\":\"https://example.org/b\"}")
        )
    }

    @Test fun textBeforeACompletedEventIsReleasedWithItsOwnLineage() = runBlocking {
        val lineage = OutputLineage(OutputOrigin.MODEL_TEXT, "primary-call")
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                emit(ProviderEvent.TextDelta("Yes [AP](https://apnews.com/article/orion-example-", lineage))
                emit(ProviderEvent.TextDelta("dead-3f1c0a97be5d4d8a6e00) and [un", lineage))
                emit(ProviderEvent.Completed)
            }
        }
        val events = CitationCheckedSession(source) { observed }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(ProviderEvent.Completed, events.last())
        val text = events.filterIsInstance<ProviderEvent.TextDelta>()
        assertEquals("Yes [AP]($report) and [un", text.joinToString("") { it.text })
        assertTrue(text.all { it.lineage == lineage })
    }

    @Test fun repeatedClaimNumbersKeepTheirDestinationAcrossStreamingChunks() {
        val text = "First. [S1]($report) Follow-up. [S1]($report) Unconfirmed.[2](https://unseen.example/a)"
        val expected = "First. [S1]($report) Follow-up. [S1]($report) Unconfirmed."
        for (split in 0..text.length) {
            val links = CitationLinks(observed, compact = true)
            val result = links.accept(text.take(split)) + links.accept(text.drop(split)) + links.finish()
            assertEquals("split $split", expected, result)
        }
    }
}
