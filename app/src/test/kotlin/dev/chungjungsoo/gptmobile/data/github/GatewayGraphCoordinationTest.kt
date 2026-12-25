package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayGraphCoordinationTest {
    @Test fun unrelatedRepositoryCompletesWhileOriginalCheckpointKeepsItsOwner() = runTest {
        val locks = GatewayGraphCoordination()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async {
            locks.withLock("repo-a") {
                entered.complete(Unit)
                release.await()
                "original-job"
            }
        }
        entered.await()
        val same = async { locks.withLock("repo-a") { "same-checkpoint" } }
        yield()
        assertFalse(same.isCompleted)
        assertEquals("other", async { locks.withLock("repo-b") { "other" } }.await())
        release.complete(Unit)
        assertEquals("original-job", first.await())
        assertEquals("same-checkpoint", same.await())
    }

    @Test fun boundedConcurrencyAndCancellationReleaseEveryLock() = runTest {
        val locks = GatewayGraphCoordination(maxConcurrent = 2)
        val release = CompletableDeferred<Unit>()
        var active = 0
        var maximum = 0
        val tasks = (0..7).map { index ->
            async {
                locks.withLock("repo-$index") {
                    active++
                    maximum = maxOf(maximum, active)
                    try {
                        release.await()
                    } finally {
                        active--
                    }
                }
            }
        }
        repeat(10) { yield() }
        assertEquals(2, active)
        tasks.last().cancelAndJoin()
        release.complete(Unit)
        tasks.dropLast(1).awaitAll()
        assertEquals(2, maximum)
        assertEquals(0, active)
        assertEquals("recovered", locks.withLock("repo-7") { "recovered" })
    }

    @Test fun profileAndAccountAliasesOfOneBranchKeepTheSameCheckpointLock() {
        val first = GitHubConversationContext("first", "Owner", "Repo", "main", "a".repeat(40), "model-a")
        val alias = first.copy(connectionUid = "alias", mainProfileUid = "model-b", commitSha = "b".repeat(40), owner = "owner", repo = "repo")
        assertEquals(GatewayGraphCoordination.key(first), GatewayGraphCoordination.key(alias))
        assertTrue(GatewayGraphCoordination.key(first) != GatewayGraphCoordination.key(first.copy(ref = "feature")))
    }
}
