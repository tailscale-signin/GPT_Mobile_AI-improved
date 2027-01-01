package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatInteractionContractTest {
    @Test
    fun oneSwitchForExistingAndFutureProfilesWithoutSharingCredentials() {
        val connection = ToolPluginId.connection("server")
        val plugin = ToolPluginId.NEWS
        val previous = ProfileBehaviorSettings(toolPluginStates = mapOf(plugin to false, connection to false))
        val enabled = AppFeatureSettings(profileBehavior = mapOf("work" to previous)).withToolPluginEnabled(plugin, true)
        val disabled = enabled.withProfileToolPluginEnabled("personal", plugin, false)
        for (uid in listOf("personal", "work", "new")) {
            assertTrue(enabled.isToolPluginEnabledForProfile(uid, plugin))
            assertFalse(disabled.isToolPluginEnabledForProfile(uid, plugin))
        }
        assertFalse(enabled.isToolPluginEnabledForProfile("work", connection))
        assertFalse(enabled.isToolPluginEnabledForProfile("work", ToolPluginId.AMAZON_SEARCH))
    }

    @Test
    fun invisibleQuestionsAndOptionsDoNotReserveSpace() {
        val prompt = ChatClarification("Which build?", listOf(ClarificationOption("First"), ClarificationOption("Second")), false)
        assertTrue(prompt.hasVisibleChoices())
        assertFalse(prompt.copy(question = "  \u200B\uFEFF ").hasVisibleChoices())
        assertFalse(prompt.copy(options = emptyList()).hasVisibleChoices())
        assertFalse(prompt.copy(options = prompt.options + ClarificationOption("**")).hasVisibleChoices())
    }

    private fun worker(id: String, start: Long) =
        ModelInvocation(id, "run", "turn", "private-provider", "private-model", "ultra-advisor-approach", 10, 20, startedAt = start)

    @Test
    fun distinctAgentRowsSettleIndependentlyWithoutLeakingOtherRuns() {
        val first = worker("a", 1)
        val second = worker("b", 2)
        val feed = PreviewTaskFeed.EMPTY.withAgentPreviews(
            "run",
            listOf(second, first, first, worker("c", 0).copy(parentRunId = "other")),
            true,
            true,
            false
        )
        assertEquals(2, feed.groups.size)
        assertTrue(feed.groups.all { it.live && "private" !in it.headline })
        val settled = PreviewTaskFeed.EMPTY.withAgentPreviews(
            "run",
            listOf(first.copy(status = "COMPLETED"), second),
            true,
            true,
            false
        )
        assertEquals(feed.groups.map { it.id }, settled.groups.map { it.id })
        assertTrue(settled.groups.first().summary != null)
        assertTrue(settled.groups.last().live)
        val stopped = PreviewTaskFeed.EMPTY.withAgentPreviews("run", listOf(first), true, false, false)
        assertEquals(PreviewTaskState.INTERRUPTED, stopped.groups.single().state)
        assertFalse(stopped.live)
    }

    @Test
    fun ultraWriterAndWorkersKeepTheirNumbersAsTheTeamGrows() {
        val writer = worker("writer", 0).copy(kind = "primary")
        val first = worker("a", 1)
        val initial = PreviewTaskFeed.EMPTY.withAgentPreviews("run", listOf(writer, first), true, true, false)
        val expanded = PreviewTaskFeed.EMPTY.withAgentPreviews("run", listOf(writer, first, worker("b", 2)), true, true, true)
        assertEquals(listOf("Agent 1: Thinking", "Agent 2: Reviewing evidence"), initial.groups.map { it.headline })
        assertEquals(initial.groups.map { it.id }, expanded.groups.take(2).map { it.id })
        assertEquals(listOf("Agent 1: Writing the answer", "Agent 2: Reviewing evidence", "Agent 3: Reviewing evidence"), expanded.groups.map { it.headline })
        assertTrue(expanded.groups.all { it.live })
    }

    @Test
    fun gatewayOnlyReviewsSurviveWithoutLocalInvocationsAndRetainTheirWireNumbers() {
        fun project(agents: Set<Int>, running: Boolean = true, ultra: Boolean = true, calls: List<ModelInvocation> = emptyList()) =
            PreviewTaskFeed.EMPTY.withAgentPreviews("run", calls, ultra, running, false, agents)

        val started = project(setOf(2, 1))
        assertEquals(listOf("Gateway reviewer 1: Checking findings", "Gateway reviewer 2: Checking findings"), started.groups.map { it.headline })
        assertTrue(started.groups.all { it.live })
        val remaining = started.groups.last()
        assertEquals(remaining, project(setOf(2)).groups.single())
        assertEquals(remaining, project(setOf(2), calls = listOf(worker("local", 0))).groups.last())
        assertFalse(project(setOf(2), running = false).live)
        assertFalse(project(setOf(2), ultra = false).live)
        assertTrue(project(emptySet()).groups.none { "gateway" in it.id })
    }

    @Test
    fun largeUnmeasuredTailDoesNotJumpMultipleScreens() {
        val motion = ChatFollowMotion()
        repeat(30) { assertTrue(motion.advance(100_000f, 1000f, 16_666_667L) < 300f) }
        assertEquals(0f, motion.advance(500f, 0f, 16_666_667L), 0f)
    }
}
