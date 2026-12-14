package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResearchReportDrawObserverTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compositionWithoutContentDrawDoesNotAcknowledgeAReport() {
        val owner = OutputTraceOwner("report-run", 7, "report-part", 42, "writer", OutputOrigin.APPLICATION_REPORT)
        var allowDraw by mutableStateOf(false)
        val text = "A saved report with retained source citations."
        val observed = mutableListOf<ResearchReportDrawObservation>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalResearchReportDrawObserver provides { observed += it }) {
                    ChatMarkdown(text, outputTrace = owner, modifier = Modifier.drawWithContent { if (allowDraw) drawContent() })
                }
            }
        }
        drawPreparedContent(text)
        compose.runOnIdle {
            assertTrue(observed.isEmpty())
            allowDraw = true
        }
        drawPreparedContent(text)
        compose.runOnIdle {
            assertTrue(observed.isNotEmpty())
            assertTrue(observed.all { it.owner == owner && it.contentDigest == researchHash(text) })
        }
    }

    @Test fun changingTheReportRevisionRequiresTheNewContentTreeToDraw() {
        var revision by mutableStateOf("first-revision")
        var allowDraw by mutableStateOf(true)
        val observed = mutableListOf<String>()
        val owner = OutputTraceOwner("report-run", 7, "report-part", 42, "writer", OutputOrigin.APPLICATION_REPORT)
        compose.setContent {
            MaterialTheme {
                key(revision) {
                    val boundRevision = revision
                    CompositionLocalProvider(
                        LocalResearchReportDrawObserver provides { drawn ->
                            if (drawn.contentDigest == researchHash("Saved report $boundRevision.")) observed += boundRevision
                        }
                    ) {
                        ChatMarkdown("Saved report $boundRevision.", outputTrace = owner, modifier = Modifier.drawWithContent { if (allowDraw) drawContent() })
                    }
                }
            }
        }
        drawPreparedContent("Saved report first-revision.")
        compose.runOnIdle {
            assertTrue("first-revision" in observed)
            allowDraw = false
            revision = "second-revision"
        }
        drawPreparedContent("Saved report second-revision.")
        compose.runOnIdle {
            assertEquals(0, observed.count { it == "second-revision" })
            allowDraw = true
        }
        drawPreparedContent("Saved report second-revision.")
        compose.runOnIdle { assertTrue("second-revision" in observed) }
    }

    @Test fun unknownProvenanceStillNeedsTheExactReportInputAndAnActualDraw() {
        val report = "The complete saved report with its exact retained citations."
        val expected = researchHash(report)
        val owner = OutputTraceOwner("report-run", 7, "report-part", 42, "writer", OutputOrigin.UNKNOWN)
        var displayed by mutableStateOf("A different part of the same message.")
        var allowDraw by mutableStateOf(true)
        val observed = mutableListOf<ResearchReportDrawObservation>()
        val acknowledged = mutableListOf<ResearchReportDrawObservation>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalResearchReportDrawObserver provides { drawn ->
                        observed += drawn
                        if (drawn.matchesReport(42, "report-run", 7, expected, false)) acknowledged += drawn
                    }
                ) {
                    ChatMarkdown(displayed, outputTrace = owner, modifier = Modifier.drawWithContent { if (allowDraw) drawContent() })
                }
            }
        }
        drawPreparedContent("A different part of the same message.")
        compose.runOnIdle {
            assertTrue(observed.isNotEmpty())
            assertTrue(acknowledged.isEmpty())
            allowDraw = false
            displayed = report
        }
        drawPreparedContent(report)
        compose.runOnIdle {
            assertTrue(acknowledged.isEmpty())
            allowDraw = true
        }
        drawPreparedContent(report)
        compose.runOnIdle {
            assertTrue(acknowledged.isNotEmpty())
            assertTrue(acknowledged.all { it.owner.origin == OutputOrigin.UNKNOWN && it.contentDigest == expected })
        }
    }

    private fun drawPreparedContent(text: String) {
        compose.waitUntil(timeoutMillis = 5000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // Background preparation establishes semantics. A native capture drives
        // the actual draw pass, including the test's drawWithContent boundary.
        compose.onRoot().captureToImage()
    }
}
