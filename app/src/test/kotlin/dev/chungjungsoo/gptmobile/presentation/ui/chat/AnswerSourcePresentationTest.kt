package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerSourcePresentationTest {
    @Test fun numberedSourcesRetainDestinationsAcrossParagraphsWithoutAReferenceFooter() {
        val numbers = AnswerCitations()
        val answer = "First. [AP](https://apnews.com/a) Second [S7](https://small.example/b).\n\n## Sources\n- [AP](https://apnews.com/a)"
        assertEquals("First. [1](https://apnews.com/a) Second [2](https://small.example/b).", answerWithoutSourceLists(answer, numbers))
        assertEquals("Again. [1](https://apnews.com/a)", answerWithoutSourceLists("Again. [AP](https://apnews.com/a)", numbers))
        assertEquals("First. Second.", answerWithoutSourceLists(answer))
    }

    @Test fun contextualLabelsAndCodeAreNotDisguisedAsCitations() {
        val source = "Read the [original statement](https://apnews.com/a) and `[2](https://example.org/b)`."
        assertEquals(source, answerWithoutSourceLists(source, AnswerCitations()))
        assertEquals("Update.", answerWithoutSourceLists("Update. [1](https://user@host.example/b)", AnswerCitations()))
    }

    @Test fun onlyUnambiguousBindingsCanPromoteABareId() {
        val answer = "First. [S7] Later. [S8]\n\n## Sources\n- [S7](https://one.example/a)\n- [S8](https://two.example/b)\n- [S8](https://third.example/c)"
        assertEquals("First. [1](https://one.example/a) Later.", answerWithoutSourceLists(answer, AnswerCitations()))
    }

    @Test fun veryLongAndParenthesizedLinksDoNotBreakArticleRendering() {
        val huge = "https://example.org/" + "a".repeat(50_000)
        val url = "https://example.org/Article_(film)"
        assertEquals("One. [1]($url)", answerWithoutSourceLists("One. [S1]($huge) [S2]($url)", AnswerCitations()))
    }

    @Test fun numericVectorsAreNotMistakenForReferences() {
        val answer = "Vectors [1] and [1, 2, 3] are data."
        assertEquals(answer, answerWithoutSourceLists(answer))
    }

    @Test fun boldSourceHeadingsAndLinkedCitationIdsStayInPickerWhileCommandsStayReadable() {
        val answer = "Run `curl https://example.org/api`. [S1](https://example.org/docs)\n\n**Sources:**\n- [Docs](https://example.org/docs)"
        assertEquals("Run `curl https://example.org/api`.", answerWithoutSourceLists(answer))
    }

    @Test fun inlineReferencesKeepReadableLabelsAndIndentedCodeRemainsUnchanged() {
        assertEquals("Read the documentation.", answerWithoutSourceLists("Read the [documentation](https://example.org/docs). [1]"))
        val code = "    Sources:\n    https://example.org/code\n    value[1]"
        assertEquals(code, answerWithoutSourceLists(code))
    }

    @Test fun referencesMoveOutOfAnswerWithoutRemovingFollowingContent() {
        val answer = "A grounded result. [S1]\n\n## Sources\n- [Documentation](https://example.org/doc)\n\n## Next steps\nKeep working."
        val display = answerWithoutSourceLists(answer)
        assertTrue(display.contains("A grounded result."))
        assertTrue(display.contains("Keep working."))
        assertFalse(display.contains("https://") || display.contains("[S1]"))
        assertEquals(1, collectChatSources(answer, emptyList()).sources.size)
    }

    @Test fun codeAndSubstantiveSourceHeadingsRemainIntact() {
        val code = "```text\nSources:\nhttps://example.org\nvalue[1]\n```"
        assertEquals(code, answerWithoutSourceLists(code))
        val answer = "## Energy sources\nSolar and wind.\n\n## References\nC++ references bind to objects."
        assertEquals(answer, answerWithoutSourceLists(answer))
    }

    @Test fun nextStepsAfterReferenceListRemainVisibleWithoutAnotherHeading() {
        val answer = "A grounded result.\n\n## Sources\n- [Documentation](https://example.org/doc)\n\n**Next steps:**\nKeep working on the implementation."

        val display = answerWithoutSourceLists(answer)

        assertTrue(display.contains("**Next steps:**"))
        assertTrue(display.contains("Keep working on the implementation."))
        assertFalse(display.contains("https://"))
    }

    @Test fun unknownSitesShareOtherAndDistinctPagesRemainVisible() {
        val sources = listOf(ChatSource("https://example.org/a", "A", "example.org"), ChatSource("https://example.org/b", "B", "example.org"), ChatSource("https://github.com/repo", "Repo", "github.com"))
        assertEquals(2, filterChatSources(sources, "other").size)
        assertEquals(1, filterChatSources(sources, "github").size)
        assertEquals("github.com", filterChatSources(sources, null).first().host)
    }

    @Test fun linksResolveInReadingOrderAcrossPhotosAndRejectConflictingLaterDefinitions() {
        val first = "First. [S7] Second. [S4] Third. [2]"
        val later = "Details. [S3](https://local.example/b) [S7](https://one.example/a)"
        val footer = "## Sources\n- [S4](https://one.example/a)\n- [S4](https://other.example/c)\n- [2](https://two.example/b)"
        val code = "`[S7](https://code.example/ignore)`"
        val parts = numberAnswerFragments(listOf(first, later, footer, code, "Array [3]"))
        assertEquals("First. [1](https://one.example/a) Second. Third. [2](https://two.example/b)", parts[0])
        assertEquals("Details. [3](https://local.example/b) [1](https://one.example/a)", parts[1])
        assertEquals("", parts[2])
        assertEquals(code, parts[3])
        assertEquals("Array [3]", parts[4])
    }

    @Test fun preservesPublishersThatArePartOfASentence() {
        val linked = "Reported by [AP](https://apnews.com/a). According to [BBC](https://bbc.com/b), the talks ended."
        assertEquals("Reported by AP. According to BBC, the talks ended.", answerWithoutSourceLists(linked))
        assertEquals(linked, numberAnswerFragments(listOf(linked)).single())
    }
}
