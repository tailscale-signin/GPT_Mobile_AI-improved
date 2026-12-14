package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetrievalRuntimeCacheTest {
    private fun result() = buildJsonObject { put("queries", JsonPrimitive("source")) }

    @Test
    fun cachedOutputRechecksLiveAuthorityBeforeReuseOrNewInference() = runBlocking {
        var enabled = true
        var generations = 0
        val runtime = RetrievalRuntime(
            RetrievalIntelligenceSettings(),
            RetrievalLimits(1, 3, 2, 1, 1),
            { enabled },
            { _, _, _ ->
                generations++
                RetrievalModelOutput("{}", "profile", "model")
            },
            budget = RetrievalBudget(),
            loadCached = {
                enabled = false
                result()
            }
        )
        assertNull(runtime.infer(RetrievalStage.PLAN, "{}"))
        assertEquals(0, generations)
        assertEquals(JsonPrimitive("POLICY_CHANGED"), runtime.receipt("check")["state"])
    }

    @Test
    fun postGenerationRevocationDiscardsOptionalOutputAndDoesNotPersistIt() = runBlocking {
        var enabled = true
        var saves = 0
        val runtime = RetrievalRuntime(
            RetrievalIntelligenceSettings(),
            RetrievalLimits(1, 3, 2, 1, 1),
            { enabled },
            { _, _, _ ->
                enabled = false
                RetrievalModelOutput("{}", "profile", "model")
            },
            budget = RetrievalBudget(),
            saveCached = { _, _ -> saves++ }
        )
        assertNull(runtime.infer(RetrievalStage.PLAN, "{}"))
        assertEquals(0, saves)
        assertEquals(JsonPrimitive(1), runtime.receipt("check")["workerCalls"])
        assertEquals(JsonPrimitive("POLICY_CHANGED"), runtime.receipt("check")["state"])
    }

    @Test
    fun cacheKeysBindExactDataAndStageAndHitsAvoidAnotherModelCall() = runBlocking {
        val cache = mutableMapOf<String, JsonObject>()
        var generations = 0
        val runtime = RetrievalRuntime(
            RetrievalIntelligenceSettings(),
            RetrievalLimits(1, 3, 2, 1, 1),
            { true },
            { _, _, _ ->
                generations++
                RetrievalModelOutput("{}", "profile", "model")
            },
            budget = RetrievalBudget(),
            loadCached = { cache[it] },
            saveCached = { key, value -> cache[key] = value }
        )
        val trial = RetrievalTrialReceipt("fixture", JsonObject(emptyMap()), JsonObject(emptyMap()))
        withContext(trial) {
            runtime.infer(RetrievalStage.PLAN, "{\"task\":\"one\"}")
            runtime.infer(RetrievalStage.PLAN, "{\"task\":\"one\"}")
            runtime.infer(RetrievalStage.PLAN, "{\"task\":\"two\"}")
            runtime.infer(RetrievalStage.RANK, "{\"task\":\"one\"}")
        }
        assertEquals(3, generations)
        assertEquals(3, cache.size)
        assertEquals(JsonPrimitive(1), runtime.receipt("check")["reusedWorkerResults"])
        assertEquals(JsonPrimitive(1), trial.finish("disabled")["observedWorkerCacheHits"])
    }

    @Test
    fun disablingCachingSkipsBothReadAndWriteCallbacks() = runBlocking {
        var generations = 0
        val runtime = RetrievalRuntime(
            RetrievalIntelligenceSettings(caching = false),
            RetrievalLimits(1, 3, 2, 1, 1),
            { true },
            { _, _, _ ->
                generations++
                RetrievalModelOutput("{}", "profile", "model")
            },
            budget = RetrievalBudget(),
            loadCached = { error("Caching disabled") },
            saveCached = { _, _ -> error("Caching disabled") }
        )
        repeat(2) { runtime.infer(RetrievalStage.PLAN, "{}") }
        assertEquals(2, generations)
    }
}
