package dev.chungjungsoo.gptmobile.data.model

import androidx.compose.ui.graphics.Color
import dev.chungjungsoo.gptmobile.data.agent.AnswerBlockRepair
import dev.chungjungsoo.gptmobile.presentation.common.overlayMaterialTokens
import dev.chungjungsoo.gptmobile.presentation.common.samplesBehind
import dev.chungjungsoo.gptmobile.presentation.ui.setting.advancedResults
import dev.chungjungsoo.gptmobile.presentation.ui.setting.advancedTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperienceIntegrationTest {
    private val trend = """{"type":"line","title":"Render times","labels":["Studio","Forest"],"values":[24,48]}"""

    @Test fun visualPayloadsSurviveDisplayCompletionAndCopy() {
        val pie = "pie showData title Shares\n\"East\" : 22\n\"West\" : 38"
        val line = "xychart-beta\n title \"Render times\"\n x-axis [Studio, Forest]\n y-axis \"Minutes\" 0 --> 60\n bar [24, 48]"
        for ((language, body, type) in listOf(Triple("mermaid", pie, "distribution"), Triple("mermaid", line, "grouped-bar"), Triple("chart", trend, "line"), Triple("json", trend, "line"), Triple("", trend, "line"))) {
            val block = "```$language\n$body\n```"
            val answer = "Before\n$block\nAfter"
            assertEquals(type, AnswerDocumentV2.visual(language, body, block)?.dataset?.type)
            assertEquals("Before\nPreparing", AnswerDatasetProjection.streamingPreview(answer.substringBeforeLast("\n```"), "Preparing"))
            assertTrue(AnswerVisualCompletion.failures("Show a graph", answer).isEmpty())
            assertFalse(AnswerDatasetProjection.markdown(answer).contains("```"))
            assertEquals(1, AnswerDatasetProjection.visualRanges(answer).size)
            assertNull(AnswerBlockRepair.plan(answer, listOf("INVALID_OR_INCOMPLETE_VISUAL")))
        }
        assertTrue("48" in AnswerDatasetProjection.markdown(trend))
        assertFalse("labels" in AnswerDatasetProjection.markdown(trend))
    }

    @Test fun diagramsWithBranchesRenderWithoutLoadingUntrustedInstructions() {
        val flow = "flowchart TD\nA[\"Input\"] --> B{Ready} --> C(Proceed)\nB --> D[Wait]"
        val diagram = requireNotNull(VisualFenceAdapter.parse("mermaid", flow))
        assertEquals(listOf(listOf("Input", "Ready"), listOf("Ready", "Proceed"), listOf("Ready", "Wait")), diagram.rows)
        for (tail in listOf("\nclick A evil()", "\nB --> X[<script>]", "\nA[Duplicate] --> B", "\nC --> E[Wait]")) {
            assertNull(VisualFenceAdapter.parse("mermaid", flow + tail))
        }
        assertNull(VisualFenceAdapter.parse("chart", trend.replace("24,48", "24")))
        assertNull(VisualFenceAdapter.parse("chart", trend.replace("24,48", "24,true")))
        assertNull(VisualFenceAdapter.parse("mermaid", "xychart-beta\nx-axis [Jan, Feb]\nline [9]"))
        assertNull(VisualFenceAdapter.parse("mermaid", "pie\n\"West\" : -2"))
        assertNull(AnswerDocumentV2.visual("javascript", trend, trend))
        val ordinary = "```json\n{\"version\":2,\"name\":\"demo\"}\n```"
        assertEquals(ordinary, AnswerDatasetProjection.markdown(ordinary))
        assertEquals(ordinary, AnswerDatasetProjection.streamingPreview(ordinary, "Preparing"))
        assertEquals("Preparing", AnswerDatasetProjection.streamingPreview(trend, "Preparing"))
        val source = "```mermaid\nsequenceDiagram\nAlice->>Bob: Hello\n```"
        assertTrue(AnswerVisualCompletion.failures("Show Mermaid syntax", source).isEmpty())
        assertEquals(listOf("REQUESTED_GRAPH_MISSING"), AnswerVisualCompletion.failures("Show a graph", source))
    }

    @Test fun highUsesDiagramsOnSmallModelsWithoutOverridingTheRequestedFormat() {
        fun guide(query: String, high: Boolean = true, capacity: Int = 2048) =
            VisualPreferences.instruction(query, capacity, false, true, "Rich", true, true, high)
        assertTrue("diagram" in guide("How do tides work?"))
        assertTrue("grouped-bar" in guide("Compare render times"))
        assertFalse("native visual" in guide("How do tides work?", high = false))
        assertTrue("native visual" in guide("What happens during photosynthesis?", capacity = 8192))
        assertEquals("", guide("Write code for a chart", capacity = 8192))
        assertEquals("", guide("Explain gravity without diagrams"))
        assertEquals("", guide("How do tides work in one sentence?"))
        assertEquals("", guide("Hello"))
    }

    @Test fun advancedIndexPreservesExactControlIdentityAndLegacyTerms() {
        assertEquals(advancedTargets.size, advancedTargets.distinctBy { it.key }.size)
        assertEquals((0..6).toSet(), advancedTargets.map { it.section }.toSet())
        assertEquals(AppFeature.entries.toSet() - AppFeature.OPENROUTER_BATCH - AppFeature.LOCAL_ASSIST, advancedTargets.mapNotNull { it.feature }.toSet())
        for ((word, key) in mapOf("background blur" to "glass", "charts" to "visual-intelligence", "ultra 1.0" to "ultra", "question frequency" to "question-frequency", "prices" to AppFeature.NEW_CHAT_PRICES.name)) {
            assertTrue(word, advancedResults(word).any { it.key == key })
        }
        assertTrue(advancedResults("not a real option").isEmpty())
    }

    @Test fun dialogSamplingExcludesTheInlineSceneAndNewerWindows() {
        assertTrue(samplesBehind(false, 0f, -1f))
        assertFalse(samplesBehind(false, 0f, 0f))
        assertFalse(samplesBehind(true, 2f, -1f))
        assertTrue(samplesBehind(true, 2f, 0f))
        assertTrue(samplesBehind(true, 2f, 1f))
        assertFalse(samplesBehind(true, 2f, 2f))
        assertFalse(samplesBehind(true, 2f, 3f))
        val tokens = overlayMaterialTokens(Color.Gray, Color.Gray, Color.Gray, true, 0.05f)
        assertEquals(1f, tokens.background.alpha)
        assertEquals(1f, tokens.foreground.alpha)
    }
}
