package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class VisibleAnswerProjectionTest {
    @Test fun allTokenBoundariesMatchTheRevisionBodyAndExcludeProgress() {
        val raw = "<progress_update>Reading</progress_update>One \n\ntwo <progress_update>Checking</progress_update>three."
        val visible = "One \n\ntwo three."
        assertEquals(visible, PublicProgressParser.answerBody(raw))
        for (step in 1..raw.length) {
            val stream = PublicProgressParser()
            val pieces = raw.chunked(step).flatMap { stream.accept(it) } + stream.accept("", flush = true)
            assertEquals(visible, pieces.filterNot { it.first }.joinToString("") { it.second })
        }
    }

    @Test fun partialControlTagsAndWhitespaceStayByteExact() {
        assertEquals("  A\n\nB  ", PublicProgressParser.answerBody("  A\n\nB  "))
        assertEquals("Draft <pro", PublicProgressParser.answerBody("Draft <pro"))
        assertEquals("Draft ", PublicProgressParser.answerBody("Draft <progress_update>unfinished"))
        assertEquals("", PublicProgressParser.answerBody("<progress_update>Work</progress_update>"))
    }
}
