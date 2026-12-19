package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubContractSelectionTest {
    private data class Contract(val name: String, val actions: Set<String>)

    private val compact = Contract("github_pr_inspect__native", setOf("list", "headers", "context"))
    private val full = Contract("github_pr__native", compact.actions + setOf("reviews", "merge"))

    private fun choose(
        contracts: List<Contract>,
        action: String,
        preferred: Set<String> = emptySet()
    ) = selectGitHubContracts(
        contracts,
        preferred,
        nameOf = { it.name },
        familyOf = { it.substringBefore("__").removeSuffix("_inspect") },
        eligible = { action in it.actions }
    )

    @Test
    fun unsupportedCompactActionFallsBackToTheExactRegisteredContract() {
        for (contracts in listOf(listOf(compact, full), listOf(full, compact))) {
            assertEquals(listOf(full), choose(contracts, "reviews", setOf(compact.name)))
            assertEquals(listOf(compact), choose(contracts, "list"))
        }
    }

    @Test
    fun aRemovedContractCannotBeRevivedByNameOrPreference() {
        assertTrue(choose(listOf(compact), "merge", setOf(full.name)).isEmpty())
        assertTrue(choose(listOf(compact, full), "unknown").isEmpty())
        assertTrue(choose(emptyList(), "reviews", setOf(full.name)).isEmpty())
    }

    @Test
    fun compatibleExplicitPreferencesSurviveAndBackendsRemainSeparate() {
        val other = compact.copy(name = "github_pr_inspect__remote")
        val contracts = listOf(compact, full, other)
        assertEquals(listOf(full, other), choose(contracts, "list", setOf(full.name)))
        assertEquals(listOf(full), choose(contracts, "reviews"))
    }

    @Test
    fun changedAuthorityUnderTheSameNameRechecksTheAction() {
        val limited = full.copy(actions = setOf("list"))
        assertEquals(listOf(full), choose(listOf(full), "reviews"))
        assertTrue(choose(listOf(limited), "reviews", setOf(full.name)).isEmpty())
    }
}
