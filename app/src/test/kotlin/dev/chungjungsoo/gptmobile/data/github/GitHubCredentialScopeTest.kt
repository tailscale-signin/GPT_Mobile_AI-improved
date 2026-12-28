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

    @Test fun chatObservesNewDenialsOnceAndRechecksTheSelectedSignIn() {
        val host = "notice-${java.util.UUID.randomUUID()}.invalid"
        val credential = "synthetic-test"
        val start = GitHubCredentialScope.changes.value
        GitHubCredentialScope.observe(host, credential, "read:user")
        assertEquals(start, GitHubCredentialScope.changes.value)
        GitHubCredentialScope.observe(host, credential, "repo, admin:org, delete_repo")
        assertEquals(start + 1, GitHubCredentialScope.changes.value)
        GitHubCredentialScope.observe(host, credential, "delete_repo")
        assertEquals(start + 1, GitHubCredentialScope.changes.value)
        assertEquals(GitHubCredentialScope.Risk.EXCESSIVE, GitHubCredentialScope.risk(host, credential.toByteArray()))
        GitHubCredentialScope.connectionChanged()
        assertEquals(start + 2, GitHubCredentialScope.changes.value)
        assertEquals(GitHubCredentialScope.Risk.UNCONFIRMED, GitHubCredentialScope.risk(host, "replacement".toByteArray()))
        assertThrows(IllegalStateException::class.java) { GitHubCredentialScope.requireWritable(host, credential) }
    }

    @Test fun pauseReasonUsesOnlyKnownRightsForThisHostAndSignIn() {
        val host = "notice-${java.util.UUID.randomUUID()}.invalid"
        val credential = "synthetic-message"
        val bytes = credential.toByteArray()
        GitHubCredentialScope.observe(host, credential, "admin:org, untrusted text, repo")
        assertEquals("This sign-in can manage organizations and their members.", GitHubCredentialScope.blockReason(host, bytes))
        GitHubCredentialScope.observe(host, credential, "DELETE_REPO, delete_repo")
        GitHubCredentialScope.observe(host, credential, null)
        assertEquals("This sign-in can delete repositories and manage organizations and their members.", GitHubCredentialScope.blockReason(host.uppercase(), bytes))
        assertEquals(null, GitHubCredentialScope.blockReason(host, "replacement".toByteArray()))
        assertEquals(null, GitHubCredentialScope.blockReason("other.invalid", bytes))
    }

    @Test fun classicTokensNeedConfirmationAndOtherFormatsNeverConferAGrant() {
        assertEquals(GitHubCredentialScope.Risk.CLASSIC, GitHubCredentialScope.risk("example.invalid", "ghp_example".toByteArray()))
        assertEquals(GitHubCredentialScope.Risk.UNCONFIRMED, GitHubCredentialScope.risk("example.invalid", "github_pat_example".toByteArray()))
    }
}
