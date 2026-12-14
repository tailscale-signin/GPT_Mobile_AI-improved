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
import androidx.compose.ui.test.junit4.createComposeRule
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
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(observed.isEmpty())
            allowDraw = true
        }
        compose.waitUntil(timeoutMillis = 5000) { observed.isNotEmpty() }
        compose.runOnIdle { assertTrue(observed.all { it.owner == owner && it.contentDigest == researchHash(text) }) }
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
        compose.waitUntil(timeoutMillis = 5000) { "first-revision" in observed }
        compose.runOnIdle {
            allowDraw = false
            revision = "second-revision"
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(0, observed.count { it == "second-revision" })
            allowDraw = true
        }
        compose.waitUntil(timeoutMillis = 5000) { "second-revision" in observed }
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
        compose.waitUntil(timeoutMillis = 5000) { observed.isNotEmpty() }
        compose.runOnIdle {
            assertTrue(acknowledged.isEmpty())
            allowDraw = false
            displayed = report
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(acknowledged.isEmpty())
            allowDraw = true
        }
        compose.waitUntil(timeoutMillis = 5000) { acknowledged.isNotEmpty() }
        compose.runOnIdle { assertTrue(acknowledged.all { it.owner.origin == OutputOrigin.UNKNOWN && it.contentDigest == expected }) }
    }
}
