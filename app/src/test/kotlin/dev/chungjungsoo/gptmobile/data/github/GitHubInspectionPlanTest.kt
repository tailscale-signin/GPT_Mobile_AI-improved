package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubInspectionPlanTest {
    @Test fun excludedPullListCannotStrandChecksOrWorkflowRuns() {
        val sample = setOf("github_context:status", "github_context:checks", "github_ci:runs")
        fun waiting(operations: Set<String>?, explicitPull: Boolean, available: Boolean, observed: Boolean) =
            GitHubInspectionPlan.awaitingPull(GitHubInspectionPlan.includesPull(operations, explicitPull), available, observed)
        assertFalse(waiting(sample, false, true, false))
        assertTrue(waiting(sample, true, true, false))
        assertTrue(waiting(null, false, true, false))
        assertTrue(waiting(sample + "github_pr:list", false, true, false))
        assertFalse(waiting(sample, true, true, true))
    }

    private fun coverage(
        size: Int? = 2,
        eligible: Int = 2,
        position: Int = 2,
        observed: Boolean = true,
        indexed: Int = 2,
        supported: Int = 2,
        partial: Int = 0,
        truncated: Boolean = false,
        tree: Boolean = false,
        canDiscover: Boolean = true
    ) = GitHubInspectionPlan.coverage(size, eligible, position, observed, indexed, supported, partial, truncated, tree, canDiscover)

    @Test fun twoSelectedFilesCanFinishWhileTheRestOfTheTreeIsStillLoading() {
        val sample = coverage()
        assertTrue(sample.sampleComplete)
        assertTrue(sample.preparationFinished)
        assertFalse(sample.continueIndex)
        assertFalse(sample.repositoryComplete)
        assertFalse(coverage(tree = true).repositoryComplete)
        assertTrue(coverage(size = null).continueIndex)
        assertFalse(coverage(size = null, canDiscover = false).continueIndex)
        assertTrue(coverage(size = null, tree = true).repositoryComplete)
    }

    @Test fun partialParserCacheOrPathEvidenceDoesNotQualifyOrRepeatAnExhaustedCursor() {
        for (result in listOf(
            coverage(size = 3),
            coverage(observed = false),
            coverage(indexed = 1),
            coverage(supported = 1),
            coverage(partial = 1),
            coverage(truncated = true),
            coverage(size = 0, eligible = 0, position = 0, indexed = 0, supported = 0)
        )) {
            assertFalse(result.sampleComplete)
            assertFalse(result.preparationFinished)
            assertFalse(result.repositoryComplete)
            assertFalse(result.continueIndex)
        }
        assertTrue(coverage(position = 1, indexed = 1, supported = 1).continueIndex)
    }
}
