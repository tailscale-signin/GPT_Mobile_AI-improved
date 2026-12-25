package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GitHubRequestSchedulerStressTest {
    @Test fun nativeLogReadRetainsItsActionsCooldownAndCoreWritesStayIndependent() = runTest {
        val scheduler = GitHubRequestScheduler()
        repeat(3) {
            assertTrue(
                runCatching {
                    scheduler.executeForPath<String>("/repos/search/workflow/actions/jobs/7/logs") {
                        throw java.net.SocketTimeoutException("api.github.com")
                    }
                }.isFailure
            )
        }
        assertTrue(scheduler.transportRetryAfterMillis("get_job_logs") > 0)
        assertEquals(0L, scheduler.transportRetryAfterMillis("get_issue"))
        var actionsWrites = 0
        val blocked = runCatching {
            scheduler.executeForPath("/repos/search/workflow/actions/runs/7/rerun", readOnly = false) {
                actionsWrites++
            }
        }.exceptionOrNull()
        assertTrue(blocked is GitHubRequestCircuit.Open)
        assertEquals(0, actionsWrites)
        assertEquals("core-write", scheduler.executeForPath("/repos/search/workflow/issues/17/comments", readOnly = false) { "core-write" })
    }

    @Test fun backgroundReadRetriesWithoutAccountingCountAsOneLogicalFailure() = runTest {
        val scheduler = GitHubRequestScheduler()
        var attempts = 0
        val failure = runCatching {
            GitHubReadRetry.run {
                scheduler.executeForPath<String>("/repos/o/r/branches") {
                    attempts++
                    throw java.net.SocketTimeoutException("api.github.com")
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is java.net.SocketTimeoutException)
        assertEquals(3, attempts)
        val circuit = scheduler.metrics()["circuits"]!!.jsonObject["core"]!!.jsonObject
        assertEquals(1, circuit["consecutive_transient_failures"]!!.jsonPrimitive.intOrNull)
        assertEquals("CLOSED", circuit["state"]!!.jsonPrimitive.content)
    }

    @Test fun failedNameLookupsNeverOpenTheGitHubCircuit() = runTest {
        val scheduler = GitHubRequestScheduler()
        repeat(6) {
            assertTrue(runCatching { scheduler.executeForPath<String>("/repos/o/r/branches") { throw java.net.UnknownHostException("api.github.com") } }.isFailure)
        }
        assertEquals("ok", scheduler.executeForPath("/repos/o/r/branches") { "ok" })
        assertEquals(0L, scheduler.transportRetryAfterMillis("get_issue"))
    }

    @Test fun explicitEndpointKeepsUnkeyedGraphQlAndForcedActionsSeparateFromCore() = runTest {
        val scheduler = GitHubRequestScheduler()
        for (path in listOf("/graphql", "/repos/o/r/actions/runs")) {
            repeat(3) {
                assertTrue(
                    runCatching {
                        scheduler.executeForPath<String>(path) { throw java.net.SocketTimeoutException("api.github.com") }
                    }.isFailure
                )
            }
            assertTrue(
                runCatching {
                    scheduler.executeForPath(path) { "blocked" }
                }.exceptionOrNull() is GitHubRequestCircuit.Open
            )
        }
        assertEquals("ok", scheduler.executeForPath("/repos/search/workflow/branches?search=actions") { "ok" })
        val circuits = scheduler.metrics()["circuits"]!!.jsonObject
        assertEquals("OPEN", circuits["graphql"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals("OPEN", circuits["actions"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals("CLOSED", circuits["core"]!!.jsonObject["state"]!!.jsonPrimitive.content)
    }

    @Test fun comparisonOutageLeavesInventoryAndBranchLookupAvailable() = runTest {
        val scheduler = GitHubRequestScheduler()
        repeat(3) {
            runCatching { scheduler.executeForPath<String>("/repos/o/r/compare/base...head") { throw IOException("DNS") } }
        }
        assertTrue(scheduler.transportRetryAfterMillis("changes") > 0)
        assertEquals(0L, scheduler.transportRetryAfterMillis("branch_dependencies"))
        assertEquals("ok", scheduler.executeForPath("/repos/o/r/branches/main") { "ok" })
        assertEquals("ok", scheduler.executeForPath("/repos/compare/actions/pulls") { "ok" })
    }

    @Test fun physicalRetriesCountAsOneLogicalCircuitFailure() = runTest {
        val scheduler = GitHubRequestScheduler()
        withContext(GitHubReadRetry.Scope()) {
            repeat(3) {
                assertTrue(runCatching { scheduler.execute<String>("https://api.github.com/repos/o/r") { throw IOException("DNS") } }.isFailure)
            }
        }
        val core = scheduler.metrics()["circuits"]!!.jsonObject["core"]!!.jsonObject
        assertEquals("CLOSED", core["state"]!!.jsonPrimitive.content)
        assertEquals(1, core["consecutive_transient_failures"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun searchCircuitDoesNotPoisonCoreRepositoryReads() = runTest {
        val scheduler = GitHubRequestScheduler()
        repeat(3) {
            withContext(GitHubReadRetry.Scope()) {
                runCatching { scheduler.execute<String>("https://api.github.com/search/code?q=x") { throw IOException("DNS") } }
            }
        }
        assertTrue(runCatching { scheduler.execute<String>("https://api.github.com/search/issues?q=x") { "blocked" } }.exceptionOrNull() is GitHubRequestCircuit.Open)
        assertEquals("core-ok", scheduler.execute("https://api.github.com/repos/o/r") { "core-ok" })
        assertTrue(scheduler.transportRetryAfterMillis("search_code") > 0)
        assertEquals(0L, scheduler.transportRetryAfterMillis("repository"))
        val circuits = scheduler.metrics()["circuits"]!!.jsonObject
        assertEquals("OPEN", circuits["search"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals("CLOSED", circuits["core"]!!.jsonObject["state"]!!.jsonPrimitive.content)
    }

    @Test fun thousandIdenticalReadsHaveBoundedSubscribersAndOnePhysicalExecution() = runTest {
        val scheduler = GitHubRequestScheduler(maxJoined = 16)
        val held = CompletableDeferred<Unit>()
        var executions = 0
        val owner = async {
            scheduler.execute("immutable") {
                executions++
                held.await()
                "bytes"
            }
        }
        runCurrent()
        val readers = (1..1000).map {
            async { runCatching { scheduler.execute<String>("immutable") { error("Duplicate read") } } }
        }
        runCurrent()
        assertEquals(16, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
        assertEquals(984, scheduler.metrics()["capacity_rejections"]!!.jsonPrimitive.intOrNull)
        held.complete(Unit)
        assertEquals("bytes", owner.await())
        val results = readers.awaitAll()
        assertEquals(16, results.count { it.isSuccess })
        assertTrue(results.filter { it.isFailure }.all { it.exceptionOrNull()?.message?.startsWith("GITHUB_WAITING_CAPACITY:") == true })
        assertEquals(1, executions)
        assertEquals(0, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
        assertEquals(0, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun mutationWithReadKeyNeverReceivesTheReadResult() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 2)
        val held = CompletableDeferred<Unit>()
        val reader = async {
            scheduler.execute("same-key") {
                held.await()
                "read"
            }
        }
        runCurrent()
        val writer = async {
            scheduler.execute("same-key", readOnly = false) { "write" }
        }
        runCurrent()
        assertTrue(writer.isCompleted)
        assertEquals("write", writer.await())
        assertFalse(reader.isCompleted)
        assertEquals(0, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
        held.complete(Unit)
        assertEquals("read", reader.await())
    }

    @Test fun mutationsDoNotCoalesceWithEachOtherOrBecomeReadOwners() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 3)
        val held = CompletableDeferred<Unit>()
        val first = async {
            scheduler.execute("same-key", readOnly = false) {
                held.await()
                "first-write"
            }
        }
        runCurrent()
        val second = async {
            scheduler.execute("same-key", readOnly = false) { "second-write" }
        }
        val reader = async { scheduler.execute("same-key") { "read" } }
        runCurrent()
        assertTrue(second.isCompleted)
        assertTrue(reader.isCompleted)
        assertEquals("second-write", second.await())
        assertEquals("read", reader.await())
        held.complete(Unit)
        assertEquals("first-write", first.await())
        assertEquals(0, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun sameReadKeyCannotJoinDifferentTransportScopes() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 2)
        val held = CompletableDeferred<Unit>()
        val core = async {
            scheduler.executeForPath("/repos/o/r/branches", key = "same-key") {
                held.await()
                "core"
            }
        }
        runCurrent()
        val actions = async {
            scheduler.executeForPath("/repos/o/r/actions/runs", key = "same-key") { "actions" }
        }
        runCurrent()
        assertTrue(actions.isCompleted)
        assertEquals("actions", actions.await())
        assertFalse(core.isCompleted)
        held.complete(Unit)
        assertEquals("core", core.await())
        assertEquals(0, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun cancelledSubscriberReturnsItsSlotWithoutCancellingOwner() = runTest {
        val scheduler = GitHubRequestScheduler(maxJoined = 1)
        val held = CompletableDeferred<Unit>()
        val owner = async {
            scheduler.execute("blob") {
                held.await()
                "result"
            }
        }
        runCurrent()
        val subscriber = async { scheduler.execute<String>("blob") { error("Duplicate read") } }
        runCurrent()
        subscriber.cancelAndJoin()
        assertFalse(owner.isCancelled)
        val replacement = async { scheduler.execute<String>("blob") { error("Duplicate read") } }
        runCurrent()
        held.complete(Unit)
        assertEquals(owner.await(), replacement.await())
        assertEquals(0, scheduler.metrics()["waiting_shared_reads"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun admittedBackgroundWorkCannotBeStarvedByVisibleRequests() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 1, maxPriorityBypasses = 2)
        val held = CompletableDeferred<Unit>()
        val first = async { scheduler.execute { held.await() } }
        runCurrent()
        val order = mutableListOf<String>()
        val background = async { scheduler.execute(priority = Int.MIN_VALUE) { order += "background" } }
        val visible = (1..3).map { index -> async { scheduler.execute(priority = Int.MAX_VALUE) { order += "visible-$index" } } }
        runCurrent()
        held.complete(Unit)
        first.await()
        background.await()
        visible.awaitAll()
        assertEquals(listOf("visible-1", "visible-2", "background", "visible-3"), order)
    }

    @Test fun backgroundIndexingLeavesEveryReservedInteractiveSlotAvailable() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 3, reservedInteractiveSlots = 2)
        val backgroundHold = CompletableDeferred<Unit>()
        val interactiveHold = CompletableDeferred<Unit>()
        val first = async { scheduler.execute(priority = -1) { backgroundHold.await() } }
        runCurrent()
        var secondStarted = false
        val second = async { scheduler.execute(priority = -1) { secondStarted = true } }
        runCurrent()
        assertFalse(secondStarted)
        assertEquals(1, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
        assertEquals(2, scheduler.metrics()["reserved_interactive_slots"]!!.jsonPrimitive.intOrNull)
        assertEquals(1, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)

        var interactiveStarted = 0
        val interactive = (1..2).map {
            async {
                scheduler.execute(priority = 0) {
                    interactiveStarted++
                    interactiveHold.await()
                }
            }
        }
        runCurrent()
        assertEquals(2, interactiveStarted)
        assertEquals(3, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
        assertFalse(secondStarted)
        interactiveHold.complete(Unit)
        interactive.awaitAll()
        runCurrent()
        assertFalse(secondStarted)
        assertEquals(1, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)

        backgroundHold.complete(Unit)
        first.await()
        second.await()
        assertTrue(secondStarted)
        assertEquals(0, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
        assertEquals(0, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun backgroundGetsAnAdmissionAfterBoundedBypassesWhileForegroundStaysActive() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 2, maxPriorityBypasses = 2)
        val longRequest = CompletableDeferred<Unit>()
        val occupied = CompletableDeferred<Unit>()
        val longCaller = async { scheduler.execute { longRequest.await() } }
        val initial = async { scheduler.execute { occupied.await() } }
        runCurrent()

        val order = mutableListOf<String>()
        val background = async { scheduler.execute(priority = -1) { order.add("background") } }
        val foreground = (1..4).map { index ->
            async { scheduler.execute { order.add("foreground-$index") } }
        }
        runCurrent()
        occupied.complete(Unit)
        runCurrent()
        assertEquals(listOf("foreground-1", "foreground-2", "background", "foreground-3", "foreground-4"), order)
        assertFalse(longCaller.isCompleted)

        longRequest.complete(Unit)
        longCaller.await()
        initial.await()
        background.await()
        foreground.awaitAll()
        assertEquals(0, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun cancelledReservedCapacityWaitDoesNotDispatchOrLeakAQueueSlot() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 2, maxQueued = 1, reservedInteractiveSlots = 8)
        val held = CompletableDeferred<Unit>()
        val owner = async { scheduler.execute(priority = -1) { held.await() } }
        runCurrent()
        var cancelledStarted = false
        val cancelled = async { scheduler.execute(priority = -1) { cancelledStarted = true } }
        runCurrent()
        assertEquals(1, scheduler.metrics()["reserved_interactive_slots"]!!.jsonPrimitive.intOrNull)
        assertEquals(1, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)
        cancelled.cancelAndJoin()
        assertEquals(0, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)
        val replacement = async { scheduler.execute(priority = -1) { "replacement" } }
        runCurrent()
        assertFalse(replacement.isCompleted)
        assertEquals("interactive", scheduler.execute(priority = 0) { "interactive" })
        held.complete(Unit)
        owner.await()
        assertEquals("replacement", replacement.await())
        assertFalse(cancelledStarted)
        assertEquals(0, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
        assertEquals(0, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)
    }

    @Test fun cancellationAfterGrantReleasesThePermitForTheNextRequest() = runTest {
        val scheduler = GitHubRequestScheduler(concurrency = 1)
        val held = CompletableDeferred<Unit>()
        val owner = async { scheduler.execute { held.await() } }
        runCurrent()
        var cancelledExecuted = false
        val cancelled = async { scheduler.execute { cancelledExecuted = true } }
        val next = async { scheduler.execute { "next" } }
        runCurrent()
        owner.invokeOnCompletion { cancelled.cancel() }
        held.complete(Unit)
        owner.await()
        cancelled.cancelAndJoin()
        assertEquals("next", next.await())
        assertFalse(cancelledExecuted)
        assertEquals(0, scheduler.metrics()["active_requests"]!!.jsonPrimitive.intOrNull)
        assertEquals(0, scheduler.metrics()["queued_requests"]!!.jsonPrimitive.intOrNull)
    }
}
