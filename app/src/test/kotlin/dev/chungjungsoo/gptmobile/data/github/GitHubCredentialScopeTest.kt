package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCredentialScopeTest {
    @Test fun onlyAnActualBroadGrantRaisesTheWarning() {
        assertFalse(GitHubCredentialScope.excessive(null))
        assertFalse(GitHubCredentialScope.excessive("repo, read:enterprise, not_delete_repo"))
        assertTrue(GitHubCredentialScope.excessive("repo, DELETE_REPO"))
        assertTrue(GitHubCredentialScope.excessive("admin:enterprise, repo"))
    }

    @Test fun observedRightsBlockOnlyTheSameHostAndCredentialEvenAfterMissingHeaders() {
        val token = "synthetic-permission-test"
        val host = "test.invalid"
        GitHubCredentialScope.observe(host, token, "repo,admin:enterprise")
        GitHubCredentialScope.observe(host, token, null)
        val denied = assertThrows(IllegalStateException::class.java) { GitHubCredentialScope.requireWritable(host.uppercase(), token) }
        assertEquals(GitHubCredentialScope.WARNING, denied.message)
        assertFalse(denied.message.orEmpty().contains(token))
        GitHubCredentialScope.requireWritable(host, "replacement")
        GitHubCredentialScope.requireWritable("another.invalid", token)
    }

    @Test fun classicTokensNeedConfirmationAndOtherFormatsNeverConferAGrant() {
        assertEquals(GitHubCredentialScope.Risk.CLASSIC, GitHubCredentialScope.risk("example.invalid", "ghp_example".toByteArray()))
        assertEquals(GitHubCredentialScope.Risk.UNCONFIRMED, GitHubCredentialScope.risk("example.invalid", "github_pat_example".toByteArray()))
    }
}
