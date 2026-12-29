package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34, 36], qualifiers = "w420dp-h780dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class AnswerDatasetSweepTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dataOnlyAnswerSweepsLabelsAndValuesWithoutTintingTheComparisonBars() {
        val progress = mutableFloatStateOf(0f)
        val data = AnswerDataset(1, "table", "Results", listOf("Name", "Score"), listOf(listOf("North", "100"), listOf("South", "65")))
        val metrics = data.copy(type = "metrics", rows = listOf(listOf("Best", "95"), listOf("Worst", "70")))
        val timeline = data.copy(type = "timeline", rows = listOf(listOf("June", "Launch")))
        val diagram = data.copy(type = "diagram", rows = listOf(listOf("Root", "Branch")))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF4055), surface = Color.Black)) {
                CompositionLocalProvider(LocalAnswerSweep provides progress) {
                    val sweep = checkNotNull(rememberAnswerSweepArea(enabled = true))
                    Column(Modifier.width(320.dp).testTag("answer").then(sweep.measure)) {
                        CompositionLocalProvider(LocalAnswerSweepArea provides sweep) {
                            AnswerDataTable(data, listOf(0, 1), -1, descending = false, compareValues = true) {}
                            AnswerMetricCards(metrics, listOf(0, 1))
                            AnswerTimeline(timeline, listOf(0))
                            AnswerRelationshipDiagram(diagram)
                        }
                    }
                }
            }
        }
        val answer = compose.onNodeWithTag("answer")
        val bounds = answer.fetchSemanticsNode().boundsInRoot
        val width = bounds.width.toInt()
        fun frame(time: Float): IntArray {
            compose.runOnIdle { progress.floatValue = time }
            val image = answer.captureToImage().toPixelMap()
            assertEquals(width, image.width)
            return IntArray(image.width * image.height) { image[it % width, it / width].toArgb() }
        }
        val original = frame(0f)
        val left = frame(0.3f)
        val right = frame(0.7f)
        fun checkText(label: String, active: IntArray, inactive: IntArray) {
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.translate(-bounds.topLeft)
            val changed = (node.top.toInt() until node.bottom.toInt()).any { y ->
                (node.left.toInt() until node.right.toInt()).any { x ->
                    val i = y * width + x
                    original[i] != active[i] && original[i] == inactive[i]
                }
            }
            assertTrue("Expected a sweep on $label", changed)
        }
        for (label in listOf("Name", "North", "Best", "95", "June", "Launch")) checkText(label, left, right)
        for (label in listOf("Score", "100", "Worst", "70")) checkText(label, right, left)
        val middle = frame(0.5f)
        checkText("Branch", middle, original)
        checkText("Outgoing from Root", middle, original)
        // The longest bar spans the right cell. Its center is clear of the right-aligned digits.
        val cell = compose.onNodeWithText("100", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bar = (cell.center.y - bounds.top).toInt() * width + width * 3 / 4
        assertEquals(original[bar], right[bar])
        assertArrayEquals(original, frame(1f))
    }
}
