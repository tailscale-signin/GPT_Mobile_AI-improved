package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRepositoryCachedAccessTest {
    private val context = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile", prepareIndex = true)

    @Test fun cachedPreparationRequiresALiveReceiptAtTheSameCredentialRepositoryAndRevision() = runBlocking {
        val state = GitHubRepositoryStateStore()
        val access = PhoneRepositoryCachedAccess(state, "connection", "host:account:credential", context)
        assertFalse(access.current())
        val pending = access.capture()
        assertFalse(access.current())
        access.retain(pending)
        assertTrue(access.current())
        assertFalse(PhoneRepositoryCachedAccess(state, "connection", "host:account:rotated", context).current())
        assertFalse(PhoneRepositoryCachedAccess(state, "other", "host:account:credential", context).current())
        assertFalse(PhoneRepositoryCachedAccess(state, "connection", "host:account:credential", context.copy(commitSha = "b".repeat(40))).current())
        assertFalse(PhoneRepositoryCachedAccess(state, "connection", "host:account:credential", context.copy(repo = "other")).current())
    }

    @Test fun observedDenialRevokesOfflineParsingAcrossRestartsAndLateAdmissionsCannotRestoreIt() = runBlocking {
        for ((route, status) in listOf("/repos/owner/repo/issues" to 403, "/rate_limit" to 401)) {
            val directory = Files.createTempDirectory("cached-preparation-admission").toFile()
            try {
                val original = PhoneRepositoryCachedAccess(GitHubRepositoryStateStore(directory), "connection", "authority", context)
                val captured = original.capture()
                original.retain(captured)
                assertTrue(original.current())
                GitHubImmutableDiffCache(GitHubRepositoryStateStore(directory), "connection").invalidate("authority", route, status)
                original.retain(captured)
                assertFalse(original.current())
                val restarted = PhoneRepositoryCachedAccess(GitHubRepositoryStateStore(directory), "connection", "authority", context)
                assertFalse(restarted.current())
                restarted.retain(restarted.capture())
                assertTrue(restarted.current())
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
