package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.event
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.finding
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.input
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.project
import dev.chungjungsoo.gptmobile.data.preview.PreviewFixtures.tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewSummaryEngineTest {
    private val events = listOf(event(1, "github_read"), event(2, "github_read"))
    private fun summary(vararg text: String, answer: String? = null) =
        project(input(events, events.map { tool(it.sequence) } + text.map { finding(it) }).copy(answer = answer)).groups.first().summary

    @Test fun aSummaryIsOneParagraphOfTwoToFiveSentences() {
        val long = (1..12).joinToString(" ") { "Check number $it reports result $it for its module." }
        val text = requireNotNull(summary(long)).text
        assertFalse(text.contains('\n'))
        assertEquals(5, PreviewSummaryEngine.sentences(text).size)
        assertEquals(2, PreviewSummaryEngine.sentences(requireNotNull(summary("The build passed. The lint step failed.")).text).size)
    }

    @Test fun oneSentenceIsNotPaddedIntoASummary() {
        assertNull(summary("The build passed on the selected commit."))
        assertNull(summary())
    }

    @Test fun oneFindingAndARecordedFailureMakeAnHonestPair() {
        val mixed = listOf(events[0], event(2, "github_read", status = ToolEventStatus.FAILED, isError = true, error = "GITHUB_TRANSIENT_NETWORK"))
        val group = project(input(mixed, mixed.map { tool(it.sequence) } + finding("The parser drops the last line of every file."))).groups.single()
        assertEquals("The parser drops the last line of every file. One of the 2 steps did not finish: the connection to GitHub was lost.", group.summary?.text)
    }

    @Test fun headingsListsTablesAndCodeBecomePlainSentences() {
        val rich = """
            ### What I found

            - **Reader.kt** drops the final page
            - The `retry` flag is ignored after a timeout.

            | Check | Result |
            | --- | --- |
            | unit | failed |

            ```kotlin
            val secret = 1
            ```
            See [the run](https://example.org/run) for details.
        """.trimIndent()
        val text = requireNotNull(summary(rich)).text
        assertEquals("Reader.kt drops the final page. The retry flag is ignored after a timeout. See the run for details.", text)
    }

    @Test fun promisesNarrationAndGenericStatusAreNotFindings() {
        assertNull(summary("I'll check the workflow next. I will report back with the results."))
        assertNull(summary("I have completed 12 repository operations. Reviewing the latest result and the next step."))
        assertNull(summary("The source read returned a result for inspection. The job log read returned a result for inspection."))
    }

    @Test fun versionsFileNamesAndAbbreviationsDoNotEndASentence() {
        val text = "Version 1.2.3 of build.gradle.kts pins Kotlin 2.4. Several modules, e.g. The core, still use Dr. Smith's fork."
        assertEquals(2, PreviewSummaryEngine.sentences(text).size)
    }

    @Test fun theFinalAnswerIsNotRepeatedAboveItself() {
        val finding = "The certificate expired on 3 May. Every signing job fails until it is renewed."
        assertNotNull(summary(finding))
        assertNull(summary(finding, answer = "## Result\n\nThe certificate expired on 3 May. Every signing job fails until it is renewed.\n\nRenew it first."))
        // A different result with similar words is still news.
        assertNotNull(summary("Job 7 failed on the signing step. Job 8 passed all of its checks.", answer = "Job 9 failed on the signing step. Job 10 passed all of its checks."))
    }

    @Test fun repeatedFindingsAreToldOnceAndCaveatsSurviveSelection() {
        val once = requireNotNull(summary("The reader drops a page. The reader drops a page.", "The cache keeps every page.")).text
        assertEquals("The reader drops a page. The cache keeps every page.", once)
        val text = requireNotNull(
            summary(
                "Device behaviour is not verified yet.",
                "Module one loads quickly here. Module two loads quickly here. Module three loads quickly here. Module four loads quickly here. Module five loads quickly here. Module six loads quickly here."
            )
        ).text
        assertTrue(text.contains("Device behaviour is not verified yet."))
    }

    @Test fun nothingIsSummarizedWhileATaskStillWorksOrAfterItWasStopped() {
        val running = listOf(events[0], event(2, "github_read", status = ToolEventStatus.RUNNING))
        val timeline = running.map { tool(it.sequence) } + finding("The first file is clean. The second one is still being read.")
        assertNull(project(input(running, timeline, active = true)).groups.first().summary)
        assertNull(project(input(events, events.map { tool(it.sequence) } + finding("One file is clean. Another file is not."), status = "CANCELED")).groups.single().summary)
    }

    @Test fun aSummaryNamesItsEvidence() {
        val result = requireNotNull(summary("The first file is clean. The second file has two errors."))
        assertEquals(1, result.evidence.size)
        assertTrue(result.fingerprint.isNotBlank())
    }
}
