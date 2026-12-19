package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSemanticStageCacheTest {
    private val profile = PlatformV2(uid = "accepted", name = "Worker", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
    private fun policy(caching: Boolean = true) = ResearchIntelligencePolicy.freeze(
        ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, profile.uid), caching = caching),
        profile,
        listOf(profile),
        emptySet(),
        1000,
        cloudProcessingAllowed = true
    )
    private fun envelope(prompt: String = "Exact packet", stage: ResearchModelStage = ResearchModelStage.PLAN) = ResearchProviderBudget.compile(profile, stage, prompt, 512, TokenBudgetSettings())
    private fun reply(text: String = """{"questions":[],"queries":[]}""") = ResearchModelReply(text, "openai/gpt-4.1", "physical-original", producedAtMillis = 1500)

    @Test fun concurrentIdenticalRequestsShareOneProducerAndKeepItsReceipt() = runBlocking {
        val cache = ResearchSemanticStageCache { 2000 }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        suspend fun execute() = cache.execute("root", policy(), envelope(), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) {
            calls++
            entered.complete(Unit)
            release.await()
            reply()
        }
        val first = async { execute() }
        entered.await()
        val subscriber = async { execute() }
        yield()
        release.complete(Unit)
        val original = first.await()
        val reused = subscriber.await()
        assertEquals(1, calls)
        assertFalse(original.cacheHit)
        assertTrue(reused.cacheHit)
        assertEquals(original.invocationId, reused.invocationId)
        assertEquals(1500L, reused.producedAtMillis)
        assertFalse(reused.independent)
        assertEquals(1, cache.retainedEntries("root"))
    }

    @Test fun incompleteInvalidCappedOrUnreceiptedOutputsAreNeverRetained() = runBlocking {
        val variants = listOf(
            reply("not JSON"),
            reply().copy(transportComplete = false),
            reply().copy(transportFailure = "interrupted"),
            reply().copy(outputLimitReached = true),
            reply().copy(invocationId = null),
            reply("""{"packetComplete":false,"claims":[]}"""),
            reply("""{"claims":[]}"""),
            reply("""{"packetComplete":true,"claims":[{"text":"unsupported","quote":"long enough quotation but no source binding"}]}""")
        )
        for ((index, candidate) in variants.withIndex()) {
            val cache = ResearchSemanticStageCache { 2000 }
            var calls = 0
            val stage = if (index >= 5) ResearchModelStage.EXTRACT else ResearchModelStage.PLAN
            repeat(2) {
                cache.execute("root", policy(), envelope(stage = stage), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) {
                    calls++
                    candidate
                }
            }
            assertEquals("variant $index", 2, calls)
            assertEquals(0, cache.retainedEntries("root"))
        }
    }

    @Test fun disabledCachingAndDifferentRootPolicyPacketOrRoleCannotReuse() = runBlocking {
        val cache = ResearchSemanticStageCache { 2000 }
        var calls = 0
        suspend fun execute(root: String = "root", accepted: ResearchIntelligencePolicy = policy(), prompt: String = "Exact packet", role: ResearchModelRole = ResearchModelRole.WORKER) =
            cache.execute(root, accepted, envelope(prompt), role, "openai/gpt-4.1", {}) {
                calls++
                reply()
            }
        assertFalse(execute().cacheHit)
        assertTrue(execute().cacheHit)
        assertFalse(execute(root = "another-private-root").cacheHit)
        assertFalse(execute(accepted = policy().copy(permissionRevision = "changed-source-scope")).cacheHit)
        assertFalse(execute(prompt = "A different captured source version").cacheHit)
        assertFalse(execute(role = ResearchModelRole.EXAMINER).cacheHit)
        repeat(2) { assertFalse(execute(accepted = policy(false)).cacheHit) }
        assertEquals(7, calls)
    }

    @Test fun authorityIsRecheckedForHitsAndAfterProduction() = runBlocking {
        val cache = ResearchSemanticStageCache { 2000 }
        var allowed = true
        var calls = 0
        suspend fun execute() = cache.execute("root", policy(), envelope(), ResearchModelRole.WORKER, "openai/gpt-4.1", { check(allowed) { "revoked" } }) {
            calls++
            reply()
        }
        execute()
        allowed = false
        assertTrue(runCatching { execute() }.isFailure)
        assertEquals(1, calls)
        cache.clear("root")
        allowed = true
        assertTrue(
            runCatching {
                cache.execute("root", policy(), envelope(), ResearchModelRole.WORKER, "openai/gpt-4.1", { check(allowed) }) {
                    allowed = false
                    reply()
                }
            }.isFailure
        )
        assertEquals(0, cache.retainedEntries("root"))
    }

    @Test fun clearingDuringProductionAndExpiryCannotPublishAReusableEntry() = runBlocking {
        var time = 2000L
        val cache = ResearchSemanticStageCache { time }
        val accepted = policy()
        cache.execute("root", accepted, envelope(), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) {
            cache.clear("root")
            reply()
        }
        assertEquals(0, cache.retainedEntries("root"))
        cache.execute("root", accepted, envelope(), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) { reply() }
        assertEquals(1, cache.retainedEntries("root"))
        time = accepted.deadlineAtMillis
        assertEquals(0, cache.retainedEntries("root"))
    }

    @Test fun rootEntriesStayBoundedAndCompleteNegativeExtractionCanBeReused() = runBlocking {
        val cache = ResearchSemanticStageCache { 2000 }
        repeat(40) { index ->
            cache.execute("root", policy(), envelope("packet-$index"), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) { reply() }
        }
        assertEquals(32, cache.retainedEntries("root"))
        var calls = 0
        repeat(2) {
            val result = cache.execute("negative", policy(), envelope(stage = ResearchModelStage.EXTRACT), ResearchModelRole.WORKER, "openai/gpt-4.1", {}) {
                calls++
                reply("""{"packetComplete":true,"claims":[]}""")
            }
            assertEquals(it == 1, result.cacheHit)
        }
        assertEquals(1, calls)
    }
}
