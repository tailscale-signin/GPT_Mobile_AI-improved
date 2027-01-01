package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchContinuation
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ResearchBatchHandoffTest {
    private val objective = "Compare texture streaming techniques for VR"
    private val draft = ResearchReviewDraft(
        prompt = objective,
        rows = listOf("Compare frame time", "Discard this task", "Check memory use"),
        originalIds = listOf("Q2", "Q4", "Q7"),
        excluded = setOf(1)
    )
    private val policy = ResearchIntelligenceSettings(wallDeadlineSeconds = 1200, pageAttemptLimit = 28, acquisitionWorkers = 3)
    private val tools = ChatMcpToolConfig(
        webSearch = WebSearchOptions(includeDomains = listOf("example.org")),
        disabledToolIds = setOf("unused"),
        maxToolCalls = 7
    )

    @Test fun allLevelsAndScopesKeepEveryCheckedTaskInReviewOrder() {
        assertEquals(6, IntelligenceEffort.entries.take(6).size)
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (scope in ResearchContentScope.entries) {
                val selection = MultiSearchResearchSelection(
                    scope = scope,
                    enabledProviders = setOf("openalex"),
                    continuation = ResearchContinuation("original", 9, "root", "digest")
                ).withEffortPreset(effort)
                for (format in ResearchOutputFormat.entries) {
                    val edited = draft.copy(rows = draft.rows + "Verify on mobile", format = format)
                    val plan = edited.toBatchResearchPlan(objective, selection, policy, "profile", tools)
                    assertEquals(objective, plan.objective)
                    assertEquals(edited.selected, plan.tasks)
                    // Q4 is reserved by an excluded row. The editor picks Q5 for the new fourth row.
                    assertEquals(listOf("Q2", "Q7", "Q5"), plan.tasks.map { it.id })
                    assertEquals(format.label, plan.format)
                    assertEquals(scope, plan.scope)
                    assertEquals("profile", plan.profileUid)
                    assertEquals(effort.ordinal, plan.level)
                    assertEquals(1200, plan.seconds)
                    assertEquals(requireNotNull(selection.presetSourceTarget), plan.sourceLimit)
                    assertEquals(selection.copy(intelligence = policy, continuation = null), plan.selection)
                    val config = requireNotNull(plan.config)
                    assertEquals(plan.selection, config.research)
                    assertEquals(effort, config.intelligenceEffort)
                    assertEquals(tools.webSearch, config.webSearch)
                    assertEquals(tools.maxToolCalls, config.maxToolCalls)
                    assertEquals(tools.disabledToolIds, config.disabledToolIds)
                    assertEquals(plan.tasks.map { it.id }, config.reviewedResearchPlan?.questions?.map { it.id })
                    assertFalse(plan.prompts().contains("Discard this task"))
                    assertNull(tools.reviewedResearchPlan)
                }
            }
        }
    }

    @Test fun disabledStaleEmptyAndMalformedPlansNeverBecomePrompts() {
        val selection = MultiSearchResearchSelection().withEffortPreset(IntelligenceEffort.DEEP)
        fun blocked(
            edit: ResearchReviewDraft = draft,
            input: String = objective,
            mode: MultiSearchResearchSelection = selection,
            config: ChatMcpToolConfig = tools
        ) {
            assertThrows(IllegalArgumentException::class.java) {
                edit.toBatchResearchPlan(input, mode, policy, "profile", config)
            }
        }
        blocked(input = "Different question")
        blocked(edit = draft.copy(open = false))
        blocked(edit = draft.copy(excluded = draft.rows.indices.toSet()))
        blocked(edit = draft.copy(originalIds = listOf("Q1", "Q2", "Q1")))
        blocked(mode = selection.copy(researchToggle = false))
        blocked(config = tools.copy(allToolsDisabled = true))
        blocked(config = tools.copy(maxToolCalls = 0))
        blocked(config = tools.copy(webSearch = WebSearchOptions(includeDomains = listOf("invalid"))))
    }

    @Test fun linkScopeIsBoundOnlyToTheCurrentObjective() {
        val link = "https://example.org/current"
        val prompt = "$objective $link"
        val selection = MultiSearchResearchSelection().withEffortPreset(IntelligenceEffort.FAST)
        val config = tools.copy(webSearch = WebSearchOptions(mode = WebSearchMode.LINKS_ONLY), webLinks = listOf("https://example.org/old"))
        val plan = draft.copy(prompt = prompt).toBatchResearchPlan(prompt, selection, policy, "profile", config)
        assertEquals(listOf(link), plan.config?.webLinks)
    }
}
