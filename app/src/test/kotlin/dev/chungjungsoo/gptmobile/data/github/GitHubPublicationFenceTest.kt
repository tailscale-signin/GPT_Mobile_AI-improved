package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPublicationFenceTest {
    private val scope = "e07ec4c6c93c5ab4859f51efccce4c532e44f5df295d5ddbc2697f1b7095d0a8"

    @Test fun restAndGraphQlUseTheSameGatewayScopeButDistinctAttempts() = runBlocking {
        val claimed = mutableListOf<Pair<String, String>>()
        val fence = GitHubPublicationFence("GitHub.com", "Owner/REPO") { key, nonce ->
            claimed.add(key to nonce)
            return@GitHubPublicationFence { _: Int -> }
        }
        listOf("/repos/owner/repo/git/refs/heads/a", "/graphql", "/repos/OWNER/repo/pulls/2/merge?redacted=1").forEach {
            requireNotNull(fence.admit(it))
        }
        assertEquals(listOf(scope, scope, scope), claimed.map { it.first })
        assertEquals(3, claimed.map { it.second }.distinct().size)
        assertTrue(claimed.all { it.second.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun actualRestTargetOverridesSelectedRepositoryAndSeparatesEnterpriseHosts() = runBlocking {
        val keys = mutableSetOf<String>()
        val claim: suspend (String, String) -> (suspend (Int) -> Unit) = { key, _ ->
            keys.add(key)
            val release: suspend (Int) -> Unit = { }
            release
        }
        GitHubPublicationFence("github.com", "owner/other", claim).admit("/repos/owner/repo/contents/path")
        GitHubPublicationFence("github.com", "owner/repo", claim).admit("/repos/owner/other/pulls")
        GitHubPublicationFence("enterprise.example:8443", "owner/repo", claim).admit("/graphql")
        assertTrue(scope in keys)
        assertEquals(3, keys.size)
    }

    @Test fun uncertainAndMismatchedObservationsNeverClearAReservation() = runBlocking {
        val statuses = mutableListOf<Int>()
        val fence = GitHubPublicationFence("github.com", null) { _, _ -> error("No acquisition expected") }
        for (status in listOf(301, 408, 499, 500, 503)) {
            fence.bind("r$status") { statuses.add(it) }
            fence.finish("other", 200)
            fence.finish(null, 200)
            fence.finish("r$status", status)
            fence.finish("r$status", 200)
        }
        assertTrue(statuses.isEmpty())
    }

    @Test fun definitiveOutcomesSettleOnlyTheirOriginalReservationOnce() = runBlocking {
        val statuses = mutableListOf<String>()
        val fence = GitHubPublicationFence("github.com", null) { _, _ -> error("No acquisition expected") }
        for (id in listOf("a", "b", "c")) fence.bind(id) { statuses.add("$id=$it") }
        fence.finish("b", 422)
        fence.finish("b", 201)
        fence.finish("c", 0)
        fence.finish("a", 204)
        assertEquals(listOf("b=422", "c=0", "a=204"), statuses)
    }

    @Test fun lostSettlementRetriesOnlyTheOriginalStatusAndNeverReacquires() = runBlocking {
        var requests = 0
        val fence = GitHubPublicationFence("github.com", null) { _, _ -> error("No replay") }
        fence.bind("one") { status ->
            assertEquals(201, status)
            requests++
            throw java.io.IOException("response unavailable")
        }
        fence.finish("one", 201)
        fence.finish("one", 201)
        assertEquals(2, requests)
    }

    @Test fun ambiguousTargetsAndRefusedReservationsStopBeforeDispatch() = runBlocking {
        var issued = false
        val fence = GitHubPublicationFence("github.com", null) { _, _ -> error("already claimed") }
        assertNull(fence.admit(null))
        assertNull(fence.admit("/user"))
        for (path in listOf("/graphql", "/repos/owner/../pulls", "/repos/owner/repo/pulls")) {
            assertTrue(
                runCatching {
                    fence.admit(path)
                    issued = true
                }.isFailure
            )
        }
        assertFalse(issued)
    }
}
