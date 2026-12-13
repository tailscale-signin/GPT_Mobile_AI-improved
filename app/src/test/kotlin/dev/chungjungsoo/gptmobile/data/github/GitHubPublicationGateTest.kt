package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPublicationGateTest {
    private val claim = GitHubPublicationGate.Claim("github.com", "Owner/Repo", "implement", "topic/A", "main", 7, false)

    @Test
    fun pendingAndPausedWorkExcludePhoneWritesAcrossConversations() = runBlocking {
        suspend fun allowed(action: String, branch: String? = null, pull: Int? = null, owner: GitHubPublicationGate.Claim = claim) =
            GitHubPublicationGate.execute("GitHub.com", "owner/repo", action, branch, pull, { listOf(owner) }, { false }, { true })
        for (action in listOf("commit_files", "update_file", "delete_branch", "create_branch", "create_pull_request")) {
            assertFalse(allowed(action, "refs/heads/topic/A"))
            assertFalse(allowed(action, "main"))
            assertTrue(allowed(action, "topic/a"))
        }
        assertFalse(allowed("commit_staged_patch", "other"))
        assertFalse(allowed("merge_pull_request", pull = 7))
        assertFalse(allowed("merge_pull_request", pull = 8, owner = claim.copy(pull = null)))
        assertTrue(allowed("merge_pull_request", pull = 8))
        assertTrue(allowed("commit_files", "main", owner = claim.copy(terminal = true)))
        assertTrue(allowed("commit_files", "main", owner = claim.copy(scope = "read")))
        assertTrue(allowed("commit_files", "main", owner = claim.copy(host = "other.example")))
        assertTrue(allowed("commit_files", "main", owner = claim.copy(repository = "owner/other")))
        assertTrue(allowed("agent_merge_disable"))
    }

    @Test
    fun phoneRechecksSavedOwnerAfterConcurrentGatewayRegistration() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val saved = mutableListOf<GitHubPublicationGate.Claim>()
        val writer = async(start = CoroutineStart.UNDISPATCHED) {
            GitHubPublicationGate.register("github.com", "Owner/Repo") {
                release.await()
                saved.add(claim)
            }
        }
        val phone = async(start = CoroutineStart.UNDISPATCHED) {
            GitHubPublicationGate.execute("github.com", "owner/repo", "commit_files", "topic/A", null, { saved }, { false }, { error("Conflicting dispatch") })
        }
        assertFalse(phone.isCompleted)
        assertTrue(GitHubPublicationGate.execute("github.com", "owner/repo", "read_code", null, null, { error("Read") }, { false }, { true }))
        release.complete(Unit)
        writer.await()
        assertFalse(phone.await())
    }
}
