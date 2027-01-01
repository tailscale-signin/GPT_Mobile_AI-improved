package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h800dp-mdpi")
class ResearchAgentPreviewTest {
    @get:Rule val compose = createComposeRule()

    private fun record(number: Int, stage: String) = AssistantTimelineItem(
        AssistantTimelineItemType.NOTICE,
        content = "Research assignment $number: observed $stage.",
        progressCheckpoint = true,
        progressId = "web-acquisition:run:$number:$stage"
    )

    private fun input(vararg records: AssistantTimelineItem) = PreviewTaskInput(
        "run",
        records.toList(),
        emptyList(),
        runStatus = AgentRunStatus.RUNNING,
        active = true
    )

    @Test fun acquisitionOnlyPreviewShowsRealWorkersWithoutInventingModelInvocations() {
        val research = input(record(2, "reading"), record(1, "searching"))
        val projected = PreviewTaskFeed.EMPTY.withAgentPreviews("run", emptyList(), true, true, false, researchInput = research)
        assertEquals(listOf("Research agent 1: Searching sources", "Research agent 2: Reading sources"), projected.groups.map { it.headline })
        assertTrue(projected.groups.all { it.live && it.id.startsWith("web-acquisition:run:") })
        assertTrue(PreviewTaskFeed.EMPTY.withAgentPreviews("run", emptyList(), false, true, false, researchInput = research).groups.isEmpty())
        assertTrue(PreviewTaskFeed.EMPTY.withAgentPreviews("other", emptyList(), true, false, false, researchInput = research).groups.isEmpty())
    }

    @Test fun projectingTheWholeTimelineDoesNotCountAnEmptyPreparationRowAsAWorker() {
        val research = input(record(1, "searching"), record(2, "reading"))
        val ordinary = PreviewTaskProjector().project(research)
        val projected = ordinary.withAgentPreviews("run", emptyList(), true, true, false, researchInput = research)
        assertEquals(listOf("web-acquisition:run:1", "web-acquisition:run:2"), projected.groups.filter { it.live }.map { it.id })
        assertEquals(ordinary, ordinary.withAgentPreviews("run", emptyList(), false, true, false, researchInput = research))
    }

    @Test fun logicalWorkerNumbersDoNotChangeModelOrGatewayIdentities() {
        val call = ModelInvocation("model-call", "run", "turn", "private-provider", "private-model", "ultra-advisor-approach", 10, 20, startedAt = 1)
        val first = PreviewTaskFeed.EMPTY.withAgentPreviews("run", listOf(call), true, true, false, setOf(2), input(record(3, "reading")))
        val expanded = PreviewTaskFeed.EMPTY.withAgentPreviews("run", listOf(call), true, true, false, setOf(2), input(record(3, "complete"), record(1, "reading")))
        val stable = first.groups.associate { it.id to it.headline }
        assertEquals(stable["ultra:run:model-call"], expanded.groups.single { it.id == "ultra:run:model-call" }.headline)
        assertEquals(stable["ultra:run:gateway:2"], expanded.groups.single { it.id == "ultra:run:gateway:2" }.headline)
        assertEquals("Research agent 3: Sources collected", expanded.groups.single { it.id == "web-acquisition:run:3" }.headline)
        assertFalse(expanded.groups.single { it.id == "web-acquisition:run:3" }.live)
        assertTrue(expanded.groups.none { "private-provider" in it.headline || "private-model" in it.headline })
    }

    @Test fun renderedWorkersUpdateIndependentlyAndStopOnCompletionAndCancellation() {
        var first by mutableStateOf("searching")
        var second by mutableStateOf("searching")
        var running by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Surface {
                    val records = input(record(1, first), record(2, second)).copy(
                        active = running,
                        runStatus = if (running) AgentRunStatus.RUNNING else AgentRunStatus.CANCELED
                    )
                    ChatReplyPresentation(
                        identity = "run",
                        input = records,
                        combined = null,
                        events = emptyList(),
                        timing = null,
                        delivered = false,
                        pending = running,
                        running = running,
                        animate = false,
                        hasError = false,
                        showOutcome = false,
                        diagnostics = false,
                        debugExpanded = false,
                        onDebugChange = {},
                        icon = { Text("Reply") },
                        ultra = true,
                        answer = {}
                    )
                }
            }
        }
        compose.onNodeWithText("Research agent 1: Searching sources").assertExists()
        compose.onNodeWithText("Research agent 2: Searching sources").assertExists()
        compose.onAllNodesWithTag("preview_dots", useUnmergedTree = true).assertCountEquals(2)

        compose.runOnIdle { second = "reading" }
        compose.onNodeWithText("Research agent 2: Reading sources").assertExists()
        compose.onAllNodesWithTag("preview_dots", useUnmergedTree = true).assertCountEquals(2)

        compose.runOnIdle { first = "complete" }
        compose.onNodeWithText("Research agent 1: Sources collected").assertExists()
        compose.onAllNodesWithTag("preview_dots", useUnmergedTree = true).assertCountEquals(1)

        compose.runOnIdle { running = false }
        compose.onNodeWithText("Research agent 2: Stopped").assertExists()
        compose.onAllNodesWithTag("preview_dots", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Research agent 1: Sources collected").assertExists()
    }
}
