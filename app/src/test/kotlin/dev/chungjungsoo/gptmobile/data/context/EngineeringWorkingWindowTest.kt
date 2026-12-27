package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineeringWorkingWindowTest {
    private val adaptive = EngineeringProfileSettings(mode = EngineeringMode.ADAPTIVE, contextTarget = Int.MAX_VALUE, outputTarget = 32_768, githubOnly = false)
    private val review = "Review the selected branch against its base."

    private fun plan(task: String, route: EngineeringWorkingWindow.Route?, existing: TokenBudgetSettings = TokenBudgetSettings(contextTokens = 1_050_000), config: EngineeringProfileSettings = adaptive) =
        EngineeringAdaptivePolicy.budgets(config, task, existing, true, route)

    @Test fun freshHostWindowWidensOnlyTheHeavyAdaptivePathWithinAllCeilings() {
        val pro = EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.PRO, 1_050_000)
        assertEquals(525_000, plan(review, pro).contextTokens)
        assertEquals(787_500, plan(review, pro.copy(effort = IntelligenceEffort.ULTRA)).contextTokens)
        assertEquals(131_072, plan(review, pro.copy(liveContext = null)).contextTokens)
        assertEquals(64_000, plan(review, pro.copy(liveContext = 128_000)).contextTokens)
        assertEquals(64_000, plan(review, pro.copy(publishedContext = 128_000)).contextTokens)
        assertEquals(50_000, plan(review, pro, TokenBudgetSettings(contextTokens = 50_000)).contextTokens)
        assertEquals(32_768, plan("List branches", pro).contextTokens)
    }

    @Test fun publishedSizeAndChosenLevelWidenTheRecordedReview() {
        // The recorded run: a model with 1,050,000 tokens, level PRO, and 32,768 because of the word "review".
        assertEquals(32_768, plan(review, null).contextTokens)
        val wide = plan(review, EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.PRO))
        assertEquals(131_072, wide.contextTokens)
        assertEquals(16_384, wide.outputTokens)
        assertEquals(wide, plan("Diagnose CI failures on the selected revision.", EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.ULTRA)))
    }

    @Test fun eachLevelAsksForMoreAndQuickLevelsKeepThePreset() {
        fun at(level: IntelligenceEffort?) = plan(review, EngineeringWorkingWindow.Route(1_050_000, level)).contextTokens
        assertEquals(32_768, at(null))
        assertEquals(32_768, at(IntelligenceEffort.INSTANT))
        assertEquals(32_768, at(IntelligenceEffort.FAST))
        assertEquals(65_536, at(IntelligenceEffort.BALANCED))
        assertEquals(98_304, at(IntelligenceEffort.DEEP))
        assertEquals(131_072, at(IntelligenceEffort.PRO))
        assertEquals(32_768, plan("List branches", EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.PRO)).contextTokens)
    }

    @Test fun unknownSmallOrLimitedRoutesNeverGrowPastTheirLimit() {
        val pro = IntelligenceEffort.PRO
        assertEquals(32_768, plan(review, EngineeringWorkingWindow.Route(null, pro)).contextTokens)
        assertEquals(32_768, plan(review, EngineeringWorkingWindow.Route(Int.MAX_VALUE, pro)).contextTokens)
        // Half of the published size, and never below the preset that already applied.
        assertEquals(64_000, plan(review, EngineeringWorkingWindow.Route(128_000, pro), TokenBudgetSettings(contextTokens = 128_000)).contextTokens)
        assertEquals(16_000, plan(review, EngineeringWorkingWindow.Route(16_000, pro), TokenBudgetSettings(contextTokens = 16_000)).contextTokens)
        // A limit that the person saved stays the limit.
        assertEquals(20_000, plan(review, EngineeringWorkingWindow.Route(1_050_000, pro), TokenBudgetSettings(contextTokens = 20_000)).contextTokens)
        assertEquals(50_000, plan(review, EngineeringWorkingWindow.Route(1_050_000, pro), config = adaptive.copy(contextTarget = 50_000)).contextTokens)
        assertEquals(700, plan(review, EngineeringWorkingWindow.Route(1_050_000, pro), TokenBudgetSettings(contextTokens = 1_050_000, outputTokens = 700)).outputTokens)
    }

    @Test fun aFixedModeKeepsItsPreset() {
        val route = EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.PRO)
        assertEquals(32_768, plan("List branches", route, config = adaptive.copy(mode = EngineeringMode.DEEP)).contextTokens)
        assertEquals(8_192, plan(review, route, config = adaptive.copy(mode = EngineeringMode.QUICK)).contextTokens)
    }

    @Test fun resolvedToolsKeepTheWindowOfThePreparation() {
        val route = EngineeringWorkingWindow.Route(1_050_000, IntelligenceEffort.PRO)
        val prepared = EngineeringAdaptivePolicy.forPreparation(adaptive, review, TokenBudgetSettings(contextTokens = 1_050_000), true, true, route = route)
        val resolved = EngineeringAdaptivePolicy.forResolvedTools(adaptive, review, prepared, 1_050_000, true, true, 8, route = route)
        assertEquals(131_072, prepared.contextTokens)
        assertEquals(prepared, resolved)
    }

    @Test fun aWideWindowKeepsMoreResultsAndEveryAllocationStillFits() {
        for (context in listOf(8_192, 32_768, 65_536, 98_304, 131_072, 1_050_000)) {
            val narrow = ReplayAllowance.allocate(context, 5_500, 16_384, 4_096)
            val wide = ReplayAllowance.allocate(context, 5_500, 16_384, 4_096, wide = true)
            assertTrue(wide.replay >= narrow.replay)
            assertTrue(wide.input.toLong() + wide.replay + wide.output + wide.safety <= wide.ceiling)
            if (context <= 65_536) assertEquals(narrow, wide)
        }
        assertEquals(43_690, ReplayAllowance.allocate(131_072, 5_500, 16_384, 4_096, wide = true).replay)
        assertEquals(2_048, ReplayAllowance.githubResultTokens(32_768))
        assertEquals(8_192, ReplayAllowance.githubResultTokens(131_072))
        assertEquals(64, ReplayAllowance.githubResultTokens(512))
        assertEquals(10_922, ReplayAllowance.githubRetainedTokens(32_768))
        assertEquals(43_690, ReplayAllowance.githubRetainedTokens(131_072))
        assertEquals(43_690, ReplayAllowance.githubRetainedTokens(1_050_000))
    }
}
