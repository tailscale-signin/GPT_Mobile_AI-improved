package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubEvidencePhaseTest {
    @Test fun synchronousPlannerSpansMeasureInclusiveWorkAndPreserveFailures() {
        var now = 10L
        val rows = mutableListOf<JsonObject>()
        val phases = GitHubEvidencePhase(clock = { now }, observe = rows::add)
        assertEquals(
            7,
            phases.measureBlocking(GitHubEvidencePhase.Kind.CATALOG_PLANNING) {
                now = 40
                7
            }
        )
        assertEquals(JsonPrimitive(30), rows.single()["duration_ns"])
        assertEquals(JsonPrimitive("INCLUSIVE_PHASE_WALL_TIME"), rows.single()["duration_scope"])
        assertEquals(JsonPrimitive("OBSERVATION_ONLY"), rows.single()["authority"])
        val failure = runCatching {
            phases.measureBlocking(GitHubEvidencePhase.Kind.SCHEDULER_PLANNING) {
                now = 55
                error("selector unavailable")
            }
        }
        assertEquals("selector unavailable", failure.exceptionOrNull()?.message)
        assertEquals(JsonPrimitive(false), rows.last()["completed"])
    }

    @Test fun recordedPhaseMeasuresActualWorkAndKeepsFailureDistinctFromCompletion() = runBlocking {
        var clock = 100L
        val observations = mutableListOf<JsonObject>()
        val phases = GitHubEvidencePhase(clock = { clock }, observe = observations::add)
        assertEquals(
            7,
            phases.measure(GitHubEvidencePhase.Kind.CHECKLIST_EVALUATION) {
                clock = 350
                7
            }
        )
        assertEquals(JsonPrimitive(250L), observations.single()["duration_ns"])
        assertEquals(JsonPrimitive(true), observations.single()["completed"])
        try {
            phases.measure(GitHubEvidencePhase.Kind.CHECKPOINT_PUBLICATION) {
                clock = 700
                error("publication failed")
            }
        } catch (_: IllegalStateException) { }
        assertEquals(JsonPrimitive(false), observations.last()["completed"])
        assertEquals(JsonPrimitive("OBSERVATION_ONLY"), observations.last()["authority"])
    }

    @Test fun projectionReuseRequiresTheEntireCurrentAuthorityReceiptAndBudgetKey() {
        val cache = GitHubEvidenceEpochCache(100)
        val key = buildJsonObject {
            put("receipts", "a")
            put("authorization", "owner")
            put("remaining", 3)
        }
        val value = buildJsonObject { put("state", "NOT_TESTED") }
        cache.retain(key, value)
        assertEquals(value, cache.get(key))
        for (field in listOf("receipts", "authorization", "remaining")) assertNull(cache.get(JsonObject(key + (field to JsonPrimitive("changed")))))
        cache.retain(key, buildJsonObject { put("oversize", "x".repeat(100)) })
        assertNull(cache.get(key))
    }

    @Test fun phaseReportsObservedCacheResultAfterTheReadCompletes() = runBlocking {
        val observations = mutableListOf<JsonObject>()
        val phases = GitHubEvidencePhase(observe = observations::add)
        var reused = false
        phases.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD, observedCacheHit = { reused }) { reused = true }
        assertEquals(JsonPrimitive(true), observations.single()["cache_hit"])
        assertEquals(JsonPrimitive(true), observations.single()["completed"])
    }

    @Test fun profilerSpansCloseOnFailureAndProfilerErrorsCannotChangeTheOperationOutcome() = runBlocking {
        val observations = mutableListOf<JsonObject>()
        var ended = 0
        val phases = GitHubEvidencePhase(trace = {
            {
                ended++
                error("profiler unavailable")
            }
        }, observe = observations::add)
        val failure = runCatching { phases.measure(GitHubEvidencePhase.Kind.CHECKPOINT_PERSISTENCE) { error("storage unavailable") } }.exceptionOrNull()
        assertEquals("storage unavailable", failure?.message)
        assertEquals(1, ended)
        assertEquals(JsonPrimitive(false), observations.single()["completed"])
        assertEquals(42, phases.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { 42 })
        assertEquals(2, ended)
        assertEquals(JsonPrimitive(true), observations.last()["completed"])
        val unavailable = GitHubEvidencePhase(trace = { error("trace disabled") }, observe = observations::add)
        assertEquals(43, unavailable.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { 43 })
    }

    @Test fun observationCallbacksPreserveCancellationAndVmFailureSemantics() = runBlocking {
        val cancelled = GitHubEvidencePhase(trace = { throw CancellationException("cancelled") }, observe = {})
        assertTrue(runCatching { cancelled.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { 1 } }.exceptionOrNull() is CancellationException)
        val endCancelled = GitHubEvidencePhase(trace = { { throw CancellationException("cancelled") } }, observe = {})
        assertTrue(runCatching { endCancelled.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { 1 } }.exceptionOrNull() is CancellationException)
        val virtualMachineFailure = object : VirtualMachineError("synthetic VM failure") { }
        val brokenVm = GitHubEvidencePhase(trace = { throw virtualMachineFailure }, observe = {})
        assertEquals(virtualMachineFailure, runCatching { brokenVm.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { 1 } }.exceptionOrNull())
    }

    @Test fun cacheDetachesCallerOwnedNestedKeysAndValuesAndReleasesItsBoundedWeight() {
        val cache = GitHubEvidenceEpochCache(256)
        val authority = mutableMapOf<String, JsonElement>("owner" to JsonPrimitive("accepted"))
        val key = JsonObject(mapOf("authority" to JsonObject(authority)))
        val rows = mutableListOf<JsonElement>(JsonPrimitive("NOT_TESTED"))
        val value = JsonObject(mapOf("rows" to JsonArray(rows)))
        val acceptedKey = buildJsonObject { put("authority", buildJsonObject { put("owner", "accepted") }) }
        val acceptedValue = buildJsonObject { put("rows", JsonArray(listOf(JsonPrimitive("NOT_TESTED")))) }
        cache.retain(key, value)
        authority["owner"] = JsonPrimitive("changed")
        rows[0] = JsonPrimitive("PASS")
        assertEquals(acceptedValue, cache.get(acceptedKey))
        assertNull(cache.get(key))
        assertTrue(cache.releaseOptionalMemory() in 1..512)
        assertNull(cache.get(acceptedKey))
        assertEquals(0L, cache.releaseOptionalMemory())
        cache.retain(buildJsonObject { put("oversizedKey", "x".repeat(256)) }, buildJsonObject { put("ok", true) })
        assertEquals(0L, cache.releaseOptionalMemory())
    }

    @Test fun concurrentExactGenerationEvaluationsReuseOneProducerAndChangedAuthorityReevaluates() = runBlocking {
        val cache = GitHubEvidenceEpochCache()
        val key = buildJsonObject { put("authorization", "accepted") }
        val value = buildJsonObject { put("state", "NOT_TESTED") }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var evaluations = 0
        suspend fun evaluate(): JsonObject {
            evaluations++
            entered.complete(Unit)
            release.await()
            return value
        }
        val first = async { cache.resolve(key, ::evaluate) }
        entered.await()
        val waiting = (1 until 32).map { async(start = CoroutineStart.UNDISPATCHED) { cache.resolve(key, ::evaluate) } }
        release.complete(Unit)
        val resolved = (listOf(first) + waiting).awaitAll()
        assertEquals(1, evaluations)
        assertEquals(31, resolved.count { it.second })
        assertTrue(resolved.all { it.first == value })
        val changed = cache.resolve(buildJsonObject { put("authorization", "changed") }, ::evaluate)
        assertEquals(false, changed.second)
        assertEquals(2, evaluations)
    }

    @Test fun mutationDuringEvaluationCannotRelabelTheSavedProjectionAsANewGeneration() = runBlocking {
        val cache = GitHubEvidenceEpochCache()
        val fields = mutableMapOf<String, JsonElement>("authorization" to JsonPrimitive("accepted"))
        val current = JsonObject(fields)
        val accepted = buildJsonObject { put("authorization", "accepted") }
        val value = buildJsonObject { put("state", "NOT_TESTED") }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pending = async {
            cache.resolve(current) {
                entered.complete(Unit)
                release.await()
                value
            }
        }
        entered.await()
        fields["authorization"] = JsonPrimitive("changed")
        release.complete(Unit)
        assertEquals(value, pending.await().first)
        assertEquals(value, cache.get(accepted))
        assertNull(cache.get(current))
    }
}
