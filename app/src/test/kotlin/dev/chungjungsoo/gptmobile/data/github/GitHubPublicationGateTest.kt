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

    @Test
    fun confirmedRejectionsReleaseMissingJobsButUncertainAndActiveWorkKeepOwnership() = runBlocking {
        suspend fun allowed(jobTerminal: Boolean?, admission: String?) =
            GitHubPublicationGate.execute(
                "github.com",
                "owner/repo",
                "commit_files",
                "topic/A",
                null,
                { listOf(claim.copy(terminal = GitHubPublicationGate.ownershipReleased(jobTerminal, admission))) },
                { false },
                { true }
            )
        for (status in listOf(400, 403, 409, 412, 422, 429, 503)) {
            // A retained 503 admission rejection proves non-dispatch; a raw 503 cannot.
            assertTrue(allowed(null, "REJECTED:$status"))
            assertFalse(allowed(false, "REJECTED:$status"))
        }
        for (admission in listOf(null, "PENDING", "DISPATCHING", "OUTCOME_UNKNOWN", "408", "499", "503", "HTTP:503", "REJECTED:", "REJECTED:200", "REJECTED:999")) {
            assertFalse(allowed(null, admission))
            assertFalse(allowed(false, admission))
        }
        assertTrue(allowed(true, "OUTCOME_UNKNOWN"))
    }

    @Test
    fun sameRepositoryQualifiedPullHeadsCannotBypassSavedBranchOwnership() = runBlocking {
        suspend fun allowed(head: String) =
            GitHubPublicationGate.execute("github.com", "owner/repo", "create_pull_request", head, null, { listOf(claim) }, { false }, { true })
        for (head in listOf("topic/A", "Owner:topic/A", "OWNER:refs/heads/topic/A", "owner:main")) {
            assertFalse(allowed(head))
        }
        assertTrue(allowed("other:topic/A"))
        assertTrue(allowed("owner:topic/a"))
        assertTrue(allowed("owner:other"))
    }
}
