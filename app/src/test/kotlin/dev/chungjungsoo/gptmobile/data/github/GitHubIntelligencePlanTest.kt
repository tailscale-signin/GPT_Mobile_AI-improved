package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubIntelligencePlanTest {
    private val lookup = "status"
    private val investigate = "Explain how the repository handles retries"
    private val engineer = "Implement the fix in the repository and verify the tests"

    @Test fun everyEffortAdmitsOneConsistentStrategyWithoutChangingProfileGrants() {
        for (level in GitHubIntelligenceLevel.entries) {
            val saved = GitHubChatProfileOverride(intelligenceLevel = level, githubTools = false, unlimitedToolCalls = false)
            for (effort in IntelligenceEffort.entries.take(6)) {
                val expected = when (effort) {
                    IntelligenceEffort.INSTANT, IntelligenceEffort.FAST, IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> GitHubIntelligenceLevel.INTELLIGENT
                    IntelligenceEffort.DEEP -> GitHubIntelligenceLevel.DEEP_ENGINEERING
                    IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE
                }
                val quick = effort == IntelligenceEffort.INSTANT || effort == IntelligenceEffort.FAST
                val lookupLevel = if (quick) GitHubIntelligenceLevel.INSTANT else GitHubIntelligenceLevel.INTELLIGENT
                val tasks = listOf(lookup to GitHubTaskComplexity.LOOKUP, investigate to GitHubTaskComplexity.INVESTIGATION, engineer to GitHubTaskComplexity.ENGINEERING)
                for ((task, complexity) in tasks) {
                    val plan = GitHubIntelligencePlan(saved, task, effort)
                    val effective = if (complexity == GitHubTaskComplexity.LOOKUP) lookupLevel else expected
                    val label = "$level / $effort / $complexity"
                    assertEquals(label, complexity, plan.strategy.complexity)
                    assertEquals(label, effective, plan.strategy.level)
                    assertEquals(label, effort, plan.strategy.selectedEffort)
                    assertEquals(label, saved.copy(intelligenceLevel = effective), plan.preferences)
                    val receipt = plan.receipt(8192, 512, catalogEnabled = false, repetitionGuard = true)
                    val fields = receipt.getValue("settings").jsonObject.getValue("preferences").jsonObject
                    assertEquals(label, JsonPrimitive(effective.name), fields["intelligenceLevel"])
                    assertEquals(label, JsonPrimitive(false), fields["githubTools"])
                    assertEquals(label, JsonPrimitive(effort.name), receipt["selected_effort"])
                    assertEquals(label, JsonPrimitive(plan.strategy.effort.name), receipt["requested_effort"])
                    assertEquals(label, JsonPrimitive(512), receipt["resolved_output_cap"])
                    assertFalse(label, receipt.toString().contains(task))
                }
            }
            assertEquals(level, saved.intelligenceLevel)
        }
    }

    @Test fun absentSelectionAndEmptyRequestsRetainEveryNativeLevel() {
        for (level in GitHubIntelligenceLevel.entries) {
            val saved = GitHubChatProfileOverride(intelligenceLevel = level)
            val plan = GitHubIntelligencePlan(saved, engineer)
            assertEquals(saved, plan.preferences)
            assertEquals(level, plan.strategy.level)
            assertFalse("selected_effort" in plan.receipt(2048, 128, catalogEnabled = true, repetitionGuard = false))
            for (effort in IntelligenceEffort.entries.take(6)) {
                assertEquals(level, GitHubIntelligencePlan(saved, " ", effort).strategy.level)
            }
        }
    }
}
