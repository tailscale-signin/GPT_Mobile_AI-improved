package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorizedToolNamesTest {
    @Test
    fun explicitNamesRemainDistinctDespiteCaseOverlaps() {
        val names = listOf("reader", "Reader")
        assertEquals("reader", AuthorizedToolNames.resolve("reader", names).name)
        assertEquals("Reader", AuthorizedToolNames.resolve("Reader", names).name)
        val ambiguous = AuthorizedToolNames.resolve("READER", names)
        assertNull(ambiguous.name)
        assertTrue(ambiguous.ambiguous)
        assertEquals(listOf("Reader", "reader"), ambiguous.alternatives)
        assertEquals(ambiguous, AuthorizedToolNames.resolve("READER", names.reversed()))
    }

    @Test
    fun canonicalAliasesRequireOneCurrentCandidate() {
        assertEquals("github_pr__selected", AuthorizedToolNames.resolve("github_pull_request", listOf("github_pr__selected")).name)
        val ambiguous = AuthorizedToolNames.resolve("github_pull_request", listOf("github_pr__second", "github_pr__first"))
        assertTrue(ambiguous.ambiguous)
        assertEquals(listOf("github_pr__first", "github_pr__second"), ambiguous.alternatives)
        assertNull(AuthorizedToolNames.resolve("github_pull_request", emptyList()).name)
        assertFalse(AuthorizedToolNames.resolve("github_pull_request", emptyList()).ambiguous)
    }

    @Test
    fun explicitConnectionAliasNeverMovesToAnotherScope() {
        val names = listOf("github_pr__other_account")
        val result = AuthorizedToolNames.resolve("github_pull_request__github_api", names)
        assertNull(result.name)
        assertFalse(result.ambiguous)
        assertEquals("github_pr__github_api", AuthorizedToolNames.resolve("github_pull_request__github_api", names + "github_pr__github_api").name)
    }

    @Test
    fun inventoryChangesImmediatelyRemoveFormerChoices() {
        val names = mutableListOf("reader__first", "reader__second")
        assertTrue(AuthorizedToolNames.resolve("reader", names).ambiguous)
        names.remove("reader__first")
        assertEquals("reader__second", AuthorizedToolNames.resolve("reader", names).name)
        names.clear()
        assertNull(AuthorizedToolNames.resolve("reader", names).name)
    }

    @Test
    fun similarNamesAndActionsDoNotEstablishEquivalence() {
        val names = listOf("github_pr_inspect__selected", "github_pr__other", "read_file", "read_url")
        assertNull(AuthorizedToolNames.resolve("github_pull_request__selected", names).name)
        assertNull(AuthorizedToolNames.resolve("read", names).name)
        assertEquals("github_pr_inspect__selected", AuthorizedToolNames.resolve("github_pr_inspect__selected", names).name)
    }
}
